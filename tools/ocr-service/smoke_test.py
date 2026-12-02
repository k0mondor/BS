"""Real OCR smoke tests against a running gateway; uses synthetic invoices only.

OCR_SERVICE_TOKEN=... OCR_SERVICE_URL=http://127.0.0.1:8090/recognize python smoke_test.py
Requires Pillow locally. This is an acceptance check, not an OCR accuracy benchmark.
"""
import base64
import io
import json
import os
import unittest
import urllib.error
import urllib.request
from PIL import Image, ImageDraw, ImageFont


class GatewaySmoke(unittest.TestCase):
    def invoice(self, kind="PNG", pages=1):
        image = Image.new("RGB", (1100, 400), "white")
        draw = ImageDraw.Draw(image)
        font = ImageFont.load_default(size=44)
        for y, text in zip((40, 140, 240), ("INVOICE NUMBER: AB123456", "DATE: 2026-12-01", "TOTAL: 123.45")):
            draw.text((40, y), text, font=font, fill="black")
        output = io.BytesIO()
        options = {"save_all": True, "append_images": [image] * (pages - 1)} if kind == "PDF" else {}
        image.save(output, format=kind, **options)
        return output.getvalue()

    def request(self, content, mime, token=None):
        body = json.dumps({"contentType": mime, "contentBase64": base64.b64encode(content).decode()}).encode()
        request = urllib.request.Request(os.environ.get("OCR_SERVICE_URL", "http://127.0.0.1:8090/recognize"), data=body,
            headers={"Content-Type": "application/json", "Authorization": "Bearer " + (token or os.environ["OCR_SERVICE_TOKEN"])})
        try:
            with urllib.request.urlopen(request, timeout=45) as result:
                return result.status, json.load(result)
        except urllib.error.HTTPError as failure:
            return failure.code, json.load(failure)

    def test_real_png_jpeg_pdf(self):
        for kind, mime in (("PNG", "image/png"), ("JPEG", "image/jpeg"), ("PDF", "application/pdf")):
            with self.subTest(kind=kind):
                status, result = self.request(self.invoice(kind), mime)
                self.assertEqual(200, status, result)
                self.assertEqual("AB123456", result["receiptNumber"], result)
                self.assertEqual("2026-12-01", result["occurredOn"], result)
                self.assertEqual(12345, result["amountCents"], result)
                self.assertEqual("tesseract", result["provider"])

    def test_rejects_bad_token(self):
        self.assertEqual(401, self.request(self.invoice(), "image/png", "invalid-token")[0])

    def test_rejects_invalid_image(self):
        self.assertEqual(422, self.request(b"not-an-image", "image/png")[0])

    def test_pdf_page_limit(self):
        self.assertEqual(422, self.request(self.invoice("PDF", pages=4), "application/pdf")[0])


if __name__ == "__main__":
    unittest.main()
