FROM python:3.12-slim
RUN apt-get update && apt-get install -y --no-install-recommends tesseract-ocr tesseract-ocr-chi-sim poppler-utils \
    && rm -rf /var/lib/apt/lists/* \
    && pip install --no-cache-dir Pillow==13.0.0
WORKDIR /service
COPY server.py /service/server.py
RUN useradd --system --uid 10001 ocr
USER 10001
EXPOSE 8090
CMD ["python", "-u", "server.py"]
