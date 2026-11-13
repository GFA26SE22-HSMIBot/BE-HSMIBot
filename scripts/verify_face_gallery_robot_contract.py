"""Consume the actual Java regression manifest with the Robot HTTP/SSD client.

Run FaceGallerySyncIntegrationTest first. Only synthetic test artifacts are used;
this is a cross-language protocol check, not physical Pi/model acceptance.
"""

import argparse
import copy
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import sys
import tempfile
import threading


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--robot-source', required=True, type=Path)
    parser.add_argument('--artifacts', type=Path, default=Path('target/face-gallery-contract'))
    args = parser.parse_args()
    sys.path.insert(0, str(args.robot_source.resolve()))
    from robot_agent.media.face_gallery_sync import FaceGalleryApi, FaceGalleryStore, validate_manifest
    from robot_agent.media.face_gallery_embeddings import FaceGalleryEmbeddings
    from robot_agent.media.face_gallery_node import sync_cycle
    from robot_agent.media.local_media_store import StorageRootLock

    original = json.loads((args.artifacts / 'manifest.json').read_text(encoding='utf-8'))
    validate_manifest(original, original['robotId'])
    assert len(original['images']) == 1, 'Expected single-image Java synthetic fixture'
    image = (args.artifacts / 'image.png').read_bytes()
    item = original['images'][0]
    assert item['contentType'] == 'image/png'
    assert hashlib.sha256(image).hexdigest() == item['sha256'] and len(image) == item['sizeBytes']
    state = {'manifest': copy.deepcopy(original), 'reports': []}
    base = f"/api/gateway/robots/{original['robotId']}/face-gallery"

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            assert self.headers['X-Robot-Gateway-Key'] == 'synthetic-contract-key'
            if self.path == base:
                data = json.dumps({'data': state['manifest']}).encode()
                mime = 'application/json'
            else:
                assert self.path == base + f"/images/{item['imageId']}/content?version={original['version']}"
                data, mime = image, item['contentType']
            self.send_response(200)
            self.send_header('Content-Type', mime)
            self.send_header('Content-Length', str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_POST(self):
            assert self.path == base + '/sync-status'
            assert self.headers['X-Robot-Gateway-Key'] == 'synthetic-contract-key'
            report = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
            desired = state['manifest']
            assert (report['houseId'], report['version'], report['imageCount']) == (
                desired['houseId'], desired['version'], len(desired['images']))
            state['reports'].append(report)
            self.send_response(204)
            self.end_headers()

        def log_message(self, *_):
            pass

    class FixtureAi:
        def model(self):
            return {'detector': 'scrfd_10g_kps', 'recognizer': 'arcface_r100', 'fingerprint': 'a' * 64}

        def embed(self, data, mime, model):
            assert data == image and mime == 'image/png' and model == self.model()
            return [1.0] + [0.0] * 511

    server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        with tempfile.TemporaryDirectory(prefix='gallery-contract-') as directory:
            root = Path('\\\\?\\' + directory) if os.name == 'nt' else Path(directory)
            root = root / 'gallery'
            root.mkdir(mode=0o700)
            lock = StorageRootLock(root)
            try:
                api = FaceGalleryApi(f'http://127.0.0.1:{server.server_port}', original['robotId'], 'synthetic-contract-key')
                store = FaceGalleryStore(root, api)
                embeddings = FaceGalleryEmbeddings(store, FixtureAi())
                assert sync_cycle(store, embeddings) == original
                with store.read(original['houseId']) as (_, paths):
                    assert paths[0].read_bytes() == image
                empty = dict(original, images=[], version=hashlib.sha256(
                    f"face-gallery-v1|{original['robotId']}|{original['houseId']}\n".encode()).hexdigest())
                state['manifest'] = empty
                assert sync_cycle(store, embeddings) == empty
                assert not list(store.generations.rglob('*.png'))
                assert [r['state'] for r in state['reports']] == ['IMAGES_READY', 'READY'] * 2
                assert state['reports'][-1]['imageCount'] == 0
            finally:
                lock.close()
        print('FACE_GALLERY_JAVA_PYTHON_CONTRACT=PASS normalized_bytes=verified empty_revocation=verified ai=fixture')
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=3)


if __name__ == '__main__':
    main()
