# Internal face service: one process, one thread, CPU only. Models are mounted read-only at /models
# (scrfd_500m.onnx, w600k_mbf.onnx); they are never baked into the image or committed.
FROM python:3.10-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 OMP_NUM_THREADS=2 OPENBLAS_NUM_THREADS=1
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt \
    && useradd --system --home-dir /app --shell /usr/sbin/nologin face
COPY face_service.py face_image_quality.py face_enrollment.py ./
USER face
EXPOSE 8090
ENTRYPOINT ["python", "face_service.py", "--model-dir", "/models", "--host", "0.0.0.0", "--port", "8090", "--threads", "2"]
