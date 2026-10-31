"""Offline tests: SCRFD decoding, alignment, embedding encoding and the HTTP contract with a fake engine.

The real-model test runs only when HSMIBOT_FACE_MODEL_DIR holds scrfd_500m.onnx and w600k_mbf.onnx and
onnxruntime is installed; otherwise it is skipped (never reported as passing inference).
"""
import base64
import importlib.util
import json
import os
import sys
import threading
import unittest
import urllib.error
import urllib.request
from http.server import HTTPServer
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import face_service as fs  # noqa: E402


def scene(face_px=140, x=200, y=150):
    image = np.full((480, 640, 3), 90, dtype=np.uint8)
    patch = np.clip(np.random.default_rng(1).normal(128, 40, (35, 35)), 0, 255).astype(np.uint8)
    image[y:y + face_px, x:x + face_px] = cv2.resize(patch, (face_px, face_px), interpolation=cv2.INTER_NEAREST)[..., None]
    points = np.array([[.30, .38], [.70, .38], [.50, .55], [.35, .78], [.65, .78]]) * face_px + [x, y]
    return image, {'bbox': [x, y, face_px, face_px], 'confidence': 0.9, 'landmarks': points.astype(np.float32)}


class FakeEngine:
    def __init__(self, faces):
        self.faces, self.policy = faces, fs.usable_policy(40, 20.0)
        self.model = {'detector': 'scrfd_500m', 'recognizer': 'w600k_mbf', 'fingerprint': 'ab' * 12}
        self.embedded = 0

    def detect(self, image):
        return self.faces

    def embed(self, aligned):
        assert aligned.shape == (112, 112, 3)
        self.embedded += 1
        vector = np.zeros(512, dtype=np.float32)
        vector[self.embedded] = 3.0
        return fs.normalized(vector)


class DecodeTests(unittest.TestCase):
    def test_one_strong_anchor_becomes_one_face_with_landmarks(self):
        size, outputs = 64, []
        for stride in (8, 16, 32):
            count = (size // stride) ** 2 * 2
            outputs.append(np.zeros((count, 1), dtype=np.float32))
        for stride in (8, 16, 32):
            count = (size // stride) ** 2 * 2
            outputs.append(np.ones((count, 4), dtype=np.float32))
        for stride in (8, 16, 32):
            count = (size // stride) ** 2 * 2
            outputs.append(np.zeros((count, 10), dtype=np.float32))
        outputs[0][20, 0] = 0.9  # stride 8, anchor index 20 -> grid cell 10 -> (x=2, y=1) * 8
        faces = fs.decode_faces(outputs, (128, 128, 3), 0.5, size, 0.5)
        self.assertEqual(len(faces), 1)
        self.assertEqual(faces[0]['bbox'], [16, 0, 32, 32])
        self.assertEqual(faces[0]['landmarks'].shape, (5, 2))
        with self.assertRaises(ValueError):
            fs.decode_faces(outputs[:8], (128, 128, 3), 0.5, size, 0.5)

    def test_alignment_and_embedding_encoding(self):
        image, face = scene()
        self.assertEqual(fs.align_face(image, face['landmarks']).shape, (112, 112, 3))
        vector = fs.normalized(np.arange(1, 513, dtype=np.float32))
        raw = base64.b64decode(fs.encode_embedding(vector))
        self.assertEqual(len(raw), 2048)
        np.testing.assert_allclose(np.frombuffer(raw, dtype='<f4'), vector)
        for bad in (np.zeros(512), np.ones(128), np.full(512, np.nan)):
            with self.assertRaises(ValueError):
                fs.normalized(bad)

    def test_only_usable_faces_are_embedded(self):
        image, good = scene()
        _, tiny = scene(face_px=24, x=20, y=20)
        engine = FakeEngine([good, tiny])
        result = fs.analyze(engine, image)
        self.assertEqual(engine.embedded, 1)
        self.assertTrue(result['faces'][0]['quality']['passed'])
        self.assertIsNotNone(result['faces'][0]['embedding'])
        self.assertIn('TOO_SMALL', result['faces'][1]['quality']['reasons'])
        self.assertIsNone(result['faces'][1]['embedding'])
        self.assertEqual(result['image'], {'width': 640, 'height': 480})


class HttpTests(unittest.TestCase):
    def setUp(self):
        image, face = scene()
        self.jpeg = cv2.imencode('.jpg', image)[1].tobytes()
        self.server = HTTPServer(('127.0.0.1', 0), fs.handler_for(FakeEngine([face])))
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.base = 'http://127.0.0.1:%d' % self.server.server_address[1]

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()

    def call(self, path, body=None, content_type='image/jpeg'):
        request = urllib.request.Request(self.base + path, data=body, method='POST' if body is not None else 'GET')
        if body is not None:
            request.add_header('Content-Type', content_type)
        try:
            with urllib.request.urlopen(request, timeout=5) as response:
                return response.status, json.loads(response.read())
        except urllib.error.HTTPError as error:
            return error.code, json.loads(error.read())

    def test_health_and_analyze_contract(self):
        self.assertEqual(self.call('/health')[1]['model']['fingerprint'], 'ab' * 12)
        status, body = self.call('/v1/faces/analyze', self.jpeg)
        self.assertEqual(status, 200)
        face = body['faces'][0]
        self.assertEqual(set(face), {'bbox', 'det_score', 'quality', 'embedding'})
        self.assertEqual(len(base64.b64decode(face['embedding'])), 2048)

    def test_bad_requests_are_rejected_without_analysis(self):
        self.assertEqual(self.call('/v1/faces/analyze', self.jpeg, 'image/gif')[0], 415)
        self.assertEqual(self.call('/v1/faces/analyze', b'not an image')[0], 400)
        # Refused from the declared length alone, before any body is read.
        import http.client
        connection = http.client.HTTPConnection('127.0.0.1', self.server.server_address[1], timeout=5)
        connection.putrequest('POST', '/v1/faces/analyze')
        connection.putheader('Content-Type', 'image/jpeg')
        connection.putheader('Content-Length', str(fs.MAX_BYTES + 1))
        connection.endheaders()
        self.assertEqual(connection.getresponse().status, 413)
        connection.close()
        self.assertEqual(self.call('/v1/other', self.jpeg)[0], 404)


@unittest.skipUnless(importlib.util.find_spec('onnxruntime') and os.environ.get('HSMIBOT_FACE_MODEL_DIR'),
                     'Real SCRFD/MobileFaceNet inference needs onnxruntime and HSMIBOT_FACE_MODEL_DIR')
class RealModelTests(unittest.TestCase):
    def test_models_load_on_cpu_and_embed_a_detected_face(self):
        directory = Path(os.environ['HSMIBOT_FACE_MODEL_DIR'])
        engine = fs.FaceEngine(directory / 'scrfd_500m.onnx', directory / 'w600k_mbf.onnx', fs.usable_policy(40, 20.0))
        image = cv2.imread(os.environ.get('HSMIBOT_FACE_SAMPLE', ''))
        if image is None:
            self.skipTest('Set HSMIBOT_FACE_SAMPLE to a photo with one clear face')
        result = fs.analyze(engine, image)
        self.assertTrue(any(f['embedding'] for f in result['faces']))


if __name__ == '__main__':
    unittest.main()
