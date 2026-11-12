#!/usr/bin/env python3
"""Internal CPU-only face analysis for the Backend: SCRFD-500M detection, five-point ArcFace alignment and
MobileFaceNet (w600k_mbf) embeddings over ONNX Runtime.

POST /v1/faces/analyze with an image/jpeg or image/png body returns every detected face with its capture quality
and, for usable faces only, a 512-D L2-normalized embedding (base64 float32 little-endian). GET /health reports the
model fingerprint. There is no gallery, matching or identity decision here: Spring Boot owns them.

One process, one thread, one request at a time (http.server.HTTPServer is not threaded). Bind to loopback or a
private Docker network only; never publish this port. Logs carry no image bytes or embeddings.
Preprocessing mirrors HSMIBot ros2_ws/vision/scripts (infer_face_server.py, benchmark_recognition.py).
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import logging
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

import cv2
import numpy as np

import face_enrollment as enroll
import face_image_quality as fq

MAX_BYTES = 8 * 1024 * 1024
MAX_ENROLL_BYTES = 40 * 1024 * 1024
MAX_PIXELS = 25_000_000
MAX_FACES = 20
TYPES = ('image/jpeg', 'image/png')
# Standard ArcFace 112x112 reference: left eye, right eye, nose, left mouth, right mouth.
ARCFACE_TEMPLATE = np.array([[38.2946, 51.6963], [73.5318, 51.5014], [56.0252, 71.7366],
                             [41.5493, 92.3655], [70.7299, 92.2041]], dtype=np.float32)
log = logging.getLogger('face-service')


def letterbox(image, size):
    """Top-left letterbox with the SCRFD normalization from InsightFace."""
    height, width = image.shape[:2]
    scale = min(size / width, size / height)
    canvas = np.zeros((size, size, 3), dtype=np.uint8)
    canvas[:round(height * scale), :round(width * scale)] = cv2.resize(image, (round(width * scale), round(height * scale)))
    blob = cv2.dnn.blobFromImage(canvas, 1.0 / 128.0, (size, size), (127.5, 127.5, 127.5), swapRB=True, crop=False)
    return blob, scale


def decode_faces(outputs, shape, scale, size, threshold):
    """SCRFD-500M scores, distance boxes and five-point landmarks to image coordinates, after NMS."""
    if len(outputs) != 9:
        raise ValueError('Expected 9 SCRFD tensors, got %d' % len(outputs))
    image_h, image_w = shape[:2]
    boxes, scores, landmarks = [], [], []
    for level, stride in enumerate((8, 16, 32)):
        grid = size // stride
        score = np.asarray(outputs[level]).reshape(-1)
        distances = np.asarray(outputs[level + 3]).reshape(-1, 4)
        keypoints = np.asarray(outputs[level + 6]).reshape(-1, 10)
        if not score.shape[0] == distances.shape[0] == keypoints.shape[0] == grid * grid * 2:
            raise ValueError('Invalid SCRFD output shape at stride %d' % stride)
        ys, xs = np.mgrid[0:grid, 0:grid]
        anchors = np.repeat(np.stack((xs, ys), axis=-1).reshape(-1, 2), 2, axis=0).astype(np.float32) * stride
        for i in np.where(np.isfinite(score) & (score >= threshold))[0]:
            cx, cy = anchors[i]
            left, top, right, bottom = distances[i] * stride
            x1, x2 = np.clip([(cx - left) / scale, (cx + right) / scale], 0, image_w)
            y1, y2 = np.clip([(cy - top) / scale, (cy + bottom) / scale], 0, image_h)
            points = (keypoints[i].reshape(5, 2) * stride + anchors[i]) / scale
            if not (np.isfinite([x1, x2, y1, y2]).all() and np.isfinite(points).all()) or x2 <= x1 or y2 <= y1:
                continue
            bbox = [int(x1), int(y1), max(1, int(x2 - x1)), max(1, int(y2 - y1))]
            bbox[2], bbox[3] = min(bbox[2], image_w - bbox[0]), min(bbox[3], image_h - bbox[1])
            if bbox[2] <= 0 or bbox[3] <= 0:
                continue
            points[:, 0] = np.clip(points[:, 0], 0, image_w)
            points[:, 1] = np.clip(points[:, 1], 0, image_h)
            boxes.append(bbox)
            scores.append(float(score[i]))
            landmarks.append(points.astype(np.float32))
    if not boxes:
        return []
    kept = sorted((int(k) for k in np.asarray(cv2.dnn.NMSBoxes(boxes, scores, threshold, 0.4)).reshape(-1)),
                  key=lambda k: scores[k], reverse=True)[:MAX_FACES]
    return [{'bbox': boxes[k], 'confidence': scores[k], 'landmarks': landmarks[k]} for k in kept]


def align_face(image, landmarks):
    affine, _ = cv2.estimateAffinePartial2D(np.asarray(landmarks, dtype=np.float32), ARCFACE_TEMPLATE, method=cv2.LMEDS)
    if affine is None or not np.isfinite(affine).all():
        raise ValueError('Could not align face')
    return cv2.warpAffine(image, affine, (112, 112), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT, borderValue=(0, 0, 0))


def normalized(vector):
    vector = np.asarray(vector, dtype=np.float32).reshape(-1)
    norm = float(np.linalg.norm(vector))
    if vector.size != 512 or not np.isfinite(vector).all() or norm <= 1e-12:
        raise ValueError('Invalid recognition embedding')
    return vector / norm


def encode_embedding(vector):
    return base64.b64encode(np.asarray(vector, dtype='<f4').tobytes()).decode('ascii')


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, 'rb') as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b''):
            digest.update(chunk)
    return digest.hexdigest()


def usable_policy(min_face_px, min_sharpness):
    """A face worth embedding: thresholds are uncalibrated and configurable by CLI."""
    return fq.FaceImagePolicy(min_width=min_face_px, min_height=min_face_px, min_confidence=0.5, margin=2,
                              min_sharpness=min_sharpness, min_brightness=40.0, max_brightness=220.0, min_contrast=10.0,
                              max_yaw_ratio=0.45, max_roll_deg=30.0, target_face_px=112, target_sharpness=150.0)


class FaceEngine:
    """Two ONNX Runtime CPU sessions loaded once; fingerprint = hash of both exact model files."""

    def __init__(self, detector_path, recognizer_path, policy, threads=2, det_size=640, det_threshold=0.5):
        import onnxruntime as ort

        options = ort.SessionOptions()
        options.intra_op_num_threads, options.inter_op_num_threads = threads, 1
        options.log_severity_level = 3
        self.detector = ort.InferenceSession(str(detector_path), sess_options=options, providers=['CPUExecutionProvider'])
        self.recognizer = ort.InferenceSession(str(recognizer_path), sess_options=options, providers=['CPUExecutionProvider'])
        shape = self.recognizer.get_inputs()[0].shape
        if len(shape) != 4 or list(shape[1:]) != [3, 112, 112]:
            raise RuntimeError('Unexpected recognition input: %s' % (shape,))
        self.policy, self.det_size, self.det_threshold = policy, det_size, det_threshold
        self.fingerprint = hashlib.sha256((sha256_file(detector_path) + sha256_file(recognizer_path)).encode()).hexdigest()[:24]
        self.model = {'detector': 'scrfd_500m', 'recognizer': 'w600k_mbf', 'fingerprint': self.fingerprint,
                      'provider': 'CPUExecutionProvider', 'det_size': det_size}

    def detect(self, image):
        blob, scale = letterbox(image, self.det_size)
        outputs = self.detector.run(None, {self.detector.get_inputs()[0].name: blob})
        return decode_faces(outputs, image.shape, scale, self.det_size, self.det_threshold)

    def embed(self, aligned):
        blob = cv2.dnn.blobFromImage(aligned, 1.0 / 127.5, (112, 112), (127.5, 127.5, 127.5), swapRB=True, crop=False)
        return normalized(self.recognizer.run(None, {self.recognizer.get_inputs()[0].name: blob})[0])


def analyze(engine, image):
    """Faces with quality; only usable faces are aligned and embedded."""
    faces = []
    for face in engine.detect(image):
        try:
            quality = fq.assess_face(image, face, engine.policy)
        except (ValueError, cv2.error):
            quality = {'passed': False, 'score': 0.0, 'reasons': ['UNMEASURABLE']}
        embedding = encode_embedding(engine.embed(align_face(image, face['landmarks']))) if quality['passed'] else None
        faces.append({'bbox': [int(v) for v in face['bbox']], 'det_score': round(float(face['confidence']), 4),
                      'quality': {'passed': bool(quality['passed']), 'score': float(quality['score']),
                                  'reasons': list(quality['reasons'])},
                      'embedding': embedding})
    return {'model': engine.model, 'image': {'width': int(image.shape[1]), 'height': int(image.shape[0])}, 'faces': faces}


def enroll_images(engine, payloads):
    """Fail-fast registration of five photos. Embeddings are the loaded recognizer, L2-normalized."""
    if len(payloads) != enroll.SLOT_COUNT:
        return enroll._fail(0, 'FACE_ENROLLMENT_COUNT', 'cần đúng %d ảnh.' % enroll.SLOT_COUNT)
    measured = []
    for slot, payload in enumerate(payloads, start=1):
        try:
            image = enroll.transpose_bgr(decode_image(payload), enroll.jpeg_orientation(payload))
        except ValueError as exc:
            code = str(exc)
            text = 'không giải mã được ảnh.' if code == 'IMAGE_UNDECODABLE' else 'ảnh vượt quá kích thước cho phép.'
            return enroll._fail(slot, 'FACE_IMAGE_INVALID', text)
        try:
            faces = engine.detect(image)
        except (ValueError, cv2.error):
            return enroll._fail(slot, 'FACE_COUNT_INVALID', 'không đọc được khuôn mặt.')
        face = faces[0] if len(faces) == 1 else None
        bbox = face['bbox'] if face else (0, 0, 0, 0)
        try:
            ratio = enroll.pose_ratio(face['landmarks']) if face else float('nan')
            inside = enroll.landmarks_inside(face['landmarks'], image.shape[1], image.shape[0]) if face else False
        except ValueError:
            ratio, inside = float('nan'), False
        sharpness = enroll.face_sharpness(image, bbox) if face else 0.0
        rejected = enroll.reject_capture(slot, len(faces), float(face['confidence']) if face else 0.0,
                                          bbox, sharpness, inside, ratio if face else float('nan'))
        if rejected:
            return rejected
        try:
            vector = engine.embed(align_face(image, face['landmarks']))
        except (ValueError, cv2.error):
            return enroll._fail(slot, 'FACE_EMBEDDING_INVALID', 'không trích xuất được vector khuôn mặt.')
        measured.append({'slot': slot, 'pose_ratio': ratio, 'embedding': vector})
    rejected = enroll.assess_set(measured)
    if rejected:
        return rejected
    return {'ok': True, 'model': engine.model,
            'embeddings': [encode_embedding(item['embedding']) for item in measured]}


def decode_image(body):
    image = cv2.imdecode(np.frombuffer(body, dtype=np.uint8), cv2.IMREAD_COLOR)
    if image is None or image.size == 0:
        raise ValueError('IMAGE_UNDECODABLE')
    if image.shape[0] * image.shape[1] > MAX_PIXELS:
        raise ValueError('IMAGE_TOO_LARGE')
    return image


def handler_for(engine):
    class Handler(BaseHTTPRequestHandler):
        timeout = 30
        server_version = 'hsmibot-face/1'

        def _send(self, status, payload):
            data = json.dumps(payload, separators=(',', ':')).encode()
            self.send_response(status)
            self.send_header('Content-Type', 'application/json')
            self.send_header('Content-Length', str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, fmt, *args):  # method, path and status only; never bodies
            log.info('%s %s', self.command, fmt % args)

        def do_GET(self):
            if self.path != '/health':
                return self._send(404, {'error': 'NOT_FOUND'})
            self._send(200, {'status': 'UP', 'model': engine.model})

        def do_POST(self):
            if self.path == '/v1/faces/enroll':
                return self._enroll()
            if self.path != '/v1/faces/analyze':
                return self._send(404, {'error': 'NOT_FOUND'})
            if self.headers.get('Content-Type', '').split(';')[0].strip().lower() not in TYPES:
                return self._send(415, {'error': 'UNSUPPORTED_MEDIA_TYPE'})
            try:
                length = int(self.headers.get('Content-Length', ''))
            except ValueError:
                return self._send(411, {'error': 'LENGTH_REQUIRED'})
            if not 0 < length <= MAX_BYTES:
                self.close_connection = True
                return self._send(413, {'error': 'PAYLOAD_TOO_LARGE'})
            body = self.rfile.read(length)
            try:
                image = decode_image(body)
            except ValueError as exc:
                return self._send(400, {'error': str(exc)})
            try:
                self._send(200, analyze(engine, image))
            except Exception as exc:  # inference failure: no partial identity data
                log.error('Analysis failed: %s', type(exc).__name__)
                self._send(500, {'error': 'ANALYSIS_FAILED'})

        def _enroll(self):
            if self.headers.get('Content-Type', '').split(';')[0].strip().lower() != 'application/json':
                return self._send(415, {'error': 'UNSUPPORTED_MEDIA_TYPE'})
            try:
                length = int(self.headers.get('Content-Length', ''))
            except ValueError:
                return self._send(411, {'error': 'LENGTH_REQUIRED'})
            if not 0 < length <= MAX_ENROLL_BYTES:
                self.close_connection = True
                return self._send(413, {'error': 'PAYLOAD_TOO_LARGE'})
            try:
                document = json.loads(self.rfile.read(length))
                images = document.get('images')
                if not isinstance(images, list) or not all(isinstance(item, str) for item in images):
                    raise ValueError('FACE_ENROLLMENT_COUNT')
                payloads = [base64.b64decode(item, validate=True) for item in images]
            except (ValueError, KeyError, json.JSONDecodeError):
                return self._send(400, enroll._fail(0, 'FACE_ENROLLMENT_COUNT', 'cần đúng 5 ảnh JPEG hoặc PNG.'))
            try:
                result = enroll_images(engine, payloads)
            except Exception as exc:
                log.error('Enrollment failed: %s', type(exc).__name__)
                return self._send(500, {'error': 'ANALYSIS_FAILED'})
            self._send(200 if result.get('ok') else 400, result)

    return Handler


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument('--model-dir', required=True, help='Contains scrfd_500m.onnx and w600k_mbf.onnx')
    parser.add_argument('--host', default='127.0.0.1')
    parser.add_argument('--port', type=int, default=8090)
    parser.add_argument('--threads', type=int, default=2)
    parser.add_argument('--det-size', type=int, choices=(320, 640), default=640)
    parser.add_argument('--det-threshold', type=float, default=0.5)
    parser.add_argument('--min-face-px', type=int, default=40)
    parser.add_argument('--min-sharpness', type=float, default=20.0)
    args = parser.parse_args(argv)
    if not 1 <= args.threads <= 2 or not 0 < args.det_threshold < 1 or not 1024 <= args.port <= 65535:
        parser.error('Invalid configuration (threads 1..2, det-threshold 0..1, port 1024..65535)')
    directory = Path(args.model_dir)
    detector, recognizer = directory / 'scrfd_500m.onnx', directory / 'w600k_mbf.onnx'
    if not detector.is_file() or not recognizer.is_file():
        parser.error('Missing scrfd_500m.onnx or w600k_mbf.onnx in --model-dir')
    logging.basicConfig(level=logging.INFO, format='%(asctime)s %(levelname)s %(message)s', stream=sys.stderr)
    engine = FaceEngine(detector, recognizer, usable_policy(args.min_face_px, args.min_sharpness),
                        args.threads, args.det_size, args.det_threshold)
    log.info('Face service %s on %s:%d', engine.fingerprint, args.host, args.port)
    HTTPServer((args.host, args.port), handler_for(engine)).serve_forever()


if __name__ == '__main__':
    main()
