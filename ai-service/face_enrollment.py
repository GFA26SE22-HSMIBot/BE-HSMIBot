"""Enrollment checks for a fixed set of five registration photos.

Detection and ArcFace-style embedding stay in the face service. This module only
decides whether those measurements are good enough to keep, and it fails on the
first slot that breaks a rule. Thresholds are the registration policy; they are
not a liveness test.
"""
from __future__ import annotations

import math

import cv2
import numpy as np

SLOT_COUNT = 5
MIN_DET_SCORE = 0.75
MIN_FACE_PX = 112
MIN_SHARPNESS = 80.0
FRONTAL_MIN = 0.8
FRONTAL_MAX = 1.25
ANGLE_LOW = 0.65
ANGLE_HIGH = 1.55
MIN_ANGLED = 1
MIN_IDENTITY = 0.45
MAX_DUPLICATE = 0.95


def jpeg_orientation(data):
    """EXIF orientation (1..8) from a JPEG APP1 segment, or 1 when it is absent."""
    if not isinstance(data, (bytes, bytearray)) or len(data) < 4 or data[:2] != b'\xff\xd8':
        return 1
    index = 2
    while index + 4 <= len(data):
        if data[index] != 0xFF:
            return 1
        marker = data[index + 1]
        if marker in (0xD8, 0x01) or 0xD0 <= marker <= 0xD7:
            index += 2
            continue
        if marker in (0xDA, 0xD9):
            return 1
        size = int.from_bytes(data[index + 2:index + 4], 'big')
        if size < 2 or index + 2 + size > len(data):
            return 1
        if marker == 0xE1:
            segment = data[index + 4:index + 2 + size]
            if segment.startswith(b'Exif\x00\x00'):
                return _exif_orientation(segment[6:])
        index += 2 + size
    return 1


def _exif_orientation(tiff):
    if len(tiff) < 8 or tiff[:2] not in (b'II', b'MM'):
        return 1
    little = tiff[:2] == b'II'
    order = 'little' if little else 'big'
    if int.from_bytes(tiff[2:4], order) != 42:
        return 1
    offset = int.from_bytes(tiff[4:8], order)
    if offset < 8 or offset + 2 > len(tiff):
        return 1
    count = int.from_bytes(tiff[offset:offset + 2], order)
    cursor = offset + 2
    for _ in range(count):
        if cursor + 12 > len(tiff):
            return 1
        tag = int.from_bytes(tiff[cursor:cursor + 2], order)
        kind = int.from_bytes(tiff[cursor + 2:cursor + 4], order)
        n = int.from_bytes(tiff[cursor + 4:cursor + 8], order)
        if tag == 0x0112 and kind == 3 and n == 1:
            value = int.from_bytes(tiff[cursor + 8:cursor + 10], order)
            return value if 1 <= value <= 8 else 1
        cursor += 12
    return 1


def transpose_bgr(image, orientation):
    """Apply an EXIF orientation to a decoded BGR image. 1 leaves it unchanged."""
    if orientation == 2:
        return cv2.flip(image, 1)
    if orientation == 3:
        return cv2.rotate(image, cv2.ROTATE_180)
    if orientation == 4:
        return cv2.flip(image, 0)
    if orientation == 5:
        return cv2.transpose(image)
    if orientation == 6:
        return cv2.rotate(image, cv2.ROTATE_90_CLOCKWISE)
    if orientation == 7:
        return cv2.flip(cv2.transpose(image), 1)
    if orientation == 8:
        return cv2.rotate(image, cv2.ROTATE_90_COUNTERCLOCKWISE)
    return image


def pose_ratio(landmarks):
    """Horizontal nose-to-eye ratio. About 1 is frontal; far from 1 is a turn."""
    points = np.asarray(landmarks, dtype=np.float64)
    if points.shape != (5, 2) or not np.isfinite(points).all():
        raise ValueError('FACE_LANDMARKS_INVALID')
    left_eye, right_eye, nose = points[0], points[1], points[2]
    right_distance = abs(float(right_eye[0] - nose[0]))
    if right_distance < 1e-6:
        raise ValueError('FACE_LANDMARKS_INVALID')
    return abs(float(nose[0] - left_eye[0])) / right_distance


def landmarks_inside(landmarks, width, height):
    points = np.asarray(landmarks, dtype=np.float64)
    if points.shape != (5, 2) or not np.isfinite(points).all():
        return False
    return bool((points[:, 0] >= 0).all() and (points[:, 0] < width).all()
                and (points[:, 1] >= 0).all() and (points[:, 1] < height).all())


def face_sharpness(image, bbox):
    """Variance of the Laplacian on the face crop, without resizing it first."""
    x, y, width, height = (int(v) for v in bbox)
    x0, y0 = max(0, x), max(0, y)
    x1, y1 = min(image.shape[1], x + width), min(image.shape[0], y + height)
    if x1 <= x0 or y1 <= y0:
        return 0.0
    crop = image[y0:y1, x0:x1]
    gray = cv2.cvtColor(crop, cv2.COLOR_BGR2GRAY) if crop.ndim == 3 else crop
    return float(cv2.Laplacian(gray, cv2.CV_64F).var())


def _fail(slot, code, message):
    text = 'Ảnh %d: %s' % (slot, message) if slot else message[:1].upper() + message[1:]
    return {'ok': False, 'slot': int(slot), 'code': code, 'message': text}


def reject_capture(slot, face_count, det_score, bbox, sharpness, inside, ratio):
    """One photo, before it is compared with the rest of the set."""
    if face_count != 1:
        text = 'cần đúng một khuôn mặt người.' if face_count == 0 else 'chỉ được một khuôn mặt, không dùng ảnh tập thể.'
        return _fail(slot, 'FACE_COUNT_INVALID', text)
    if not math.isfinite(det_score) or det_score < MIN_DET_SCORE:
        return _fail(slot, 'FACE_DET_SCORE_LOW', 'khuôn mặt không đủ rõ (điểm phát hiện dưới %.2f).' % MIN_DET_SCORE)
    width, height = int(bbox[2]), int(bbox[3])
    if width < MIN_FACE_PX or height < MIN_FACE_PX:
        return _fail(slot, 'FACE_TOO_SMALL', 'khuôn mặt nhỏ hơn %dpx.' % MIN_FACE_PX)
    if not math.isfinite(sharpness) or sharpness < MIN_SHARPNESS:
        return _fail(slot, 'FACE_BLURRY', 'ảnh bị mờ hoặc rung.')
    if not inside or not math.isfinite(ratio):
        return _fail(slot, 'FACE_LANDMARKS_INVALID', 'mốc khuôn mặt không nằm trọn trong khung.')
    if slot == 1 and not FRONTAL_MIN <= ratio <= FRONTAL_MAX:
        return _fail(slot, 'FACE_NOT_FRONTAL', 'ảnh gốc phải chính diện, nhìn thẳng.')
    return None


def is_angled(ratio):
    return math.isfinite(ratio) and (ratio < ANGLE_LOW or ratio > ANGLE_HIGH)


def assess_set(samples):
    """samples: slot, pose_ratio, L2-normalized embedding. Fails on the first broken slot."""
    if len(samples) != SLOT_COUNT:
        return _fail(0, 'FACE_ENROLLMENT_COUNT', 'cần đúng %d ảnh.' % SLOT_COUNT)
    ratios = []
    vectors = []
    for sample in samples:
        slot = int(sample['slot'])
        ratio = float(sample['pose_ratio'])
        vector = np.asarray(sample['embedding'], dtype=np.float64).reshape(-1)
        norm = float(np.linalg.norm(vector))
        if vector.size != 512 or not np.isfinite(vector).all() or not 0.99 <= norm <= 1.01:
            return _fail(slot, 'FACE_EMBEDDING_INVALID', 'vector khuôn mặt không hợp lệ.')
        ratios.append(ratio)
        vectors.append(vector / norm)
    angled = sum(1 for ratio in ratios if is_angled(ratio))
    if angled < MIN_ANGLED:
        return _fail(0, 'FACE_ANGLE_MISSING', 'cần ít nhất một ảnh nghiêng trái hoặc nghiêng phải.')
    anchor = vectors[0]
    for index in range(1, SLOT_COUNT):
        if float(np.dot(vectors[index], anchor)) < MIN_IDENTITY:
            return _fail(index + 1, 'FACE_IDENTITY_MISMATCH', 'không cùng khuôn mặt với ảnh 1.')
    for index in range(1, SLOT_COUNT):
        for earlier in range(index):
            if float(np.dot(vectors[index], vectors[earlier])) > MAX_DUPLICATE:
                return _fail(index + 1, 'FACE_DUPLICATE', 'trùng với ảnh %d.' % (earlier + 1))
    return None
