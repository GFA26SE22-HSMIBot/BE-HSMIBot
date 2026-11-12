"""Registration rules over synthetic landmarks and vectors. No ONNX."""
import base64
import json
import struct
import sys
import unittest
from http.server import HTTPServer
from pathlib import Path
import threading
import urllib.error
import urllib.request

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import face_enrollment as fe  # noqa: E402
import face_service as fs  # noqa: E402


def unit(*pairs):
    vector = np.zeros(512, dtype=np.float64)
    for index, value in pairs:
        vector[index] = value
    return vector / np.linalg.norm(vector)


def capture(slot=1, faces=1, score=0.9, size=160, sharp=200.0, inside=True, ratio=1.0):
    return fe.reject_capture(slot, faces, score, (0, 0, size, size), sharp, inside, ratio)


def sample(slot, ratio, vector):
    return {'slot': slot, 'pose_ratio': ratio, 'embedding': vector}


class RuleTests(unittest.TestCase):
    def test_phone_portrait_orientation_is_read_and_applied(self):
        # Little-endian TIFF, one SHORT tag 0x0112 = 6 (rotate 90 CW).
        tiff = b'II*\x00' + struct.pack('<I', 8) + struct.pack('<H', 1)
        tiff += struct.pack('<HHII', 0x0112, 3, 1, 6) + struct.pack('<I', 0)
        segment = b'Exif\x00\x00' + tiff
        payload = b'\xff\xd8' + b'\xff\xe1' + struct.pack('>H', len(segment) + 2) + segment + b'\xff\xd9'
        self.assertEqual(fe.jpeg_orientation(payload), 6)
        self.assertEqual(fe.jpeg_orientation(b'\xff\xd8\xff\xd9'), 1)
        turned = fe.transpose_bgr(np.zeros((10, 30, 3), dtype=np.uint8), 6)
        self.assertEqual(turned.shape, (30, 10, 3))

    def test_pose_ratio_is_one_when_the_nose_is_centered(self):
        landmarks = [[20, 10], [80, 10], [50, 30], [30, 50], [70, 50]]
        self.assertAlmostEqual(fe.pose_ratio(landmarks), 1.0)
        turned = [[20, 10], [80, 10], [30, 30], [30, 50], [70, 50]]
        self.assertLess(fe.pose_ratio(turned), fe.ANGLE_LOW)

    def test_capture_fails_fast_on_the_first_broken_rule(self):
        self.assertEqual(capture(faces=0)['code'], 'FACE_COUNT_INVALID')
        self.assertEqual(capture(faces=3)['code'], 'FACE_COUNT_INVALID')
        self.assertEqual(capture(score=0.74)['code'], 'FACE_DET_SCORE_LOW')
        self.assertEqual(capture(size=111)['code'], 'FACE_TOO_SMALL')
        self.assertEqual(capture(sharp=79.9)['code'], 'FACE_BLURRY')
        self.assertEqual(capture(inside=False)['code'], 'FACE_LANDMARKS_INVALID')
        self.assertEqual(capture(slot=1, ratio=1.3)['code'], 'FACE_NOT_FRONTAL')
        self.assertIsNone(capture(slot=4, ratio=1.8))
        self.assertIsNone(capture())

    def test_set_requires_a_turn_the_same_person_and_distinct_frames(self):
        anchor = unit((0, 1))
        other = unit((2, 1))
        same = unit((0, 1), (3, 0.01))

        def near(axis):
            return unit((0, 0.9), (axis, 0.43589))

        good = [sample(1, 1.0, anchor), sample(2, 1.0, near(1)), sample(3, 0.9, near(2)),
                sample(4, 0.5, near(3)), sample(5, 1.7, near(4))]
        self.assertIsNone(fe.assess_set(good))
        frontal = [sample(i, 1.0, near(i)) for i in range(1, 6)]
        frontal[0] = sample(1, 1.0, anchor)
        self.assertEqual(fe.assess_set(frontal)['code'], 'FACE_ANGLE_MISSING')
        mismatch = [dict(item) for item in good]
        mismatch[2] = sample(3, 0.5, other)
        rejected = fe.assess_set(mismatch)
        self.assertEqual(rejected['code'], 'FACE_IDENTITY_MISMATCH')
        self.assertEqual(rejected['slot'], 3)
        duplicate = [dict(item) for item in good]
        duplicate[4] = sample(5, 1.7, same)
        self.assertEqual(fe.assess_set(duplicate)['code'], 'FACE_DUPLICATE')
        self.assertEqual(fe.assess_set(duplicate)['slot'], 5)

    def test_blur_uses_the_face_crop(self):
        image = np.zeros((200, 200, 3), dtype=np.uint8)
        self.assertLess(fe.face_sharpness(image, (10, 10, 120, 120)), fe.MIN_SHARPNESS)
        tile = np.indices((120, 120)).sum(axis=0) % 2 * 255
        image[10:130, 10:130] = tile[..., None]
        self.assertGreater(fe.face_sharpness(image, (10, 10, 120, 120)), fe.MIN_SHARPNESS)


def sharp_jpeg():
    image = np.zeros((240, 240, 3), dtype=np.uint8)
    tile = np.indices((160, 160)).sum(axis=0) % 2 * 255
    image[40:200, 40:200] = tile[..., None]
    return cv2.imencode('.jpg', image)[1].tobytes()


class ScriptedEngine:
    def __init__(self):
        self.model = {'detector': 'scrfd_500m', 'recognizer': 'w600k_mbf', 'fingerprint': 'ab' * 12}
        self.calls = 0

    def detect(self, image):
        self.calls += 1
        nose_x = 120 if self.calls < 4 else (70 if self.calls == 4 else 170)
        points = np.array([[80, 80], [160, 80], [nose_x, 120], [90, 160], [150, 160]], dtype=np.float32)
        return [{'bbox': [40, 40, 160, 160], 'confidence': 0.92, 'landmarks': points}]

    def embed(self, aligned):
        vector = np.zeros(512, dtype=np.float32)
        vector[0] = 1.0
        vector[self.calls] = 0.35
        return fs.normalized(vector)


class EnrollHttpTests(unittest.TestCase):
    def setUp(self):
        self.server = HTTPServer(('127.0.0.1', 0), fs.handler_for(ScriptedEngine()))
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.base = 'http://127.0.0.1:%d' % self.server.server_address[1]
        self.jpeg = sharp_jpeg()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()

    def post(self, images):
        body = json.dumps({'images': [base64.b64encode(image).decode() for image in images]}).encode()
        request = urllib.request.Request(self.base + '/v1/faces/enroll', data=body, method='POST')
        request.add_header('Content-Type', 'application/json')
        try:
            with urllib.request.urlopen(request, timeout=5) as response:
                return response.status, json.loads(response.read())
        except urllib.error.HTTPError as error:
            return error.code, json.loads(error.read())

    def test_five_varied_photos_return_normalized_vectors(self):
        status, body = self.post([self.jpeg] * 5)
        self.assertEqual(status, 200, body)
        self.assertTrue(body['ok'])
        self.assertEqual(body['model']['recognizer'], 'w600k_mbf')
        self.assertEqual(len(body['embeddings']), 5)
        for encoded in body['embeddings']:
            vector = np.frombuffer(base64.b64decode(encoded), dtype='<f4')
            self.assertEqual(vector.size, 512)
            self.assertAlmostEqual(float(np.linalg.norm(vector)), 1.0, places=5)

    def test_a_broken_first_photo_stops_the_set(self):
        status, body = self.post([b'not-a-photo'])
        self.assertEqual(status, 400)
        self.assertEqual(body['code'], 'FACE_ENROLLMENT_COUNT')


if __name__ == '__main__':
    unittest.main()
