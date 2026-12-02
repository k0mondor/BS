"""Private Tesseract gateway. No business data is retained after one request."""
import base64
import hmac
import io
import json
import os
import re
import subprocess
import tempfile
import threading
import warnings
from datetime import date
from decimal import Decimal, InvalidOperation
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from PIL import Image

Image.MAX_IMAGE_PIXELS = 20_000_000
TOKEN = os.environ.get("OCR_SERVICE_TOKEN", "")
SLOTS = threading.BoundedSemaphore(2)


def suggestions(text):
    number = re.search(r"(?:发票号码|票据号码|INVOICE\s*(?:NO\.?|NUMBER))\s*[:：#]?\s*([A-Z0-9-]{4,64})", text, re.I)
    amount = re.search(r"(?:价税合计|合计|TOTAL)\s*[:：]?\s*[¥￥$]?\s*([0-9]{1,12}(?:\.[0-9]{1,2})?)", text, re.I)
    issued = re.search(r"(20\d{2})[-/年](\d{1,2})[-/月](\d{1,2})日?", text)
    cents = None
    if amount:
        try:
            value = Decimal(amount.group(1)) * 100
            if 0 < value <= 100_000_000_000_000:
                cents = int(value)
        except InvalidOperation:
            pass
    occurred = None
    if issued:
        try:
            occurred = date(*map(int, issued.groups())).isoformat()
        except ValueError:
            pass
    return {"receiptNumber": number.group(1) if number else None, "occurredOn": occurred, "amountCents": cents}


def recognize(content, mime):
    with tempfile.TemporaryDirectory(prefix="invoice-ocr-") as directory:
        root = Path(directory)
        if mime == "application/pdf":
            source = root / "input.pdf"
            source.write_bytes(content)
            metadata = root / "info.txt"
            with metadata.open("wb") as output:
                subprocess.run(["pdfinfo", str(source)], stdout=output, stderr=subprocess.DEVNULL, timeout=5, check=True)
            if metadata.stat().st_size > 65536:
                raise ValueError("PDF_METADATA_TOO_LARGE")
            pages = re.search(r"^Pages:\s+(\d+)", metadata.read_text(errors="replace"), re.M)
            if not pages or not 1 <= int(pages.group(1)) <= 3:
                raise ValueError("PDF_PAGE_LIMIT")
            subprocess.run(["pdftoppm", "-f", "1", "-l", "3", "-scale-to", "2000", "-png", str(source), str(root / "page")],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=10, check=True)
            images = sorted(root.glob("page-*.png"))
        elif mime in ("image/png", "image/jpeg"):
            with warnings.catch_warnings():
                warnings.simplefilter("error", Image.DecompressionBombWarning)
                with Image.open(io.BytesIO(content)) as image:
                    if image.width * image.height > 20_000_000 or image.format not in ("PNG", "JPEG"):
                        raise ValueError("IMAGE_LIMIT")
                    image.convert("RGB").save(root / "page.png")
            images = [root / "page.png"]
        else:
            raise ValueError("UNSUPPORTED_TYPE")
        texts = []
        for index, image in enumerate(images):
            output = root / f"recognized-{index}"
            subprocess.run(["tesseract", str(image), str(output), "-l", "chi_sim+eng", "--psm", "6"],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=8, check=True)
            result = output.with_suffix(".txt")
            if result.stat().st_size > 65536:
                raise ValueError("TEXT_LIMIT")
            texts.append(result.read_text(encoding="utf-8", errors="replace"))
        full_text = "\n".join(texts)
        text = full_text[:16000]
        return {"provider": "tesseract", "rawText": text, "truncated": len(full_text) > len(text), **suggestions(text)}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_args):
        pass  # Do not log receipt text, credentials or request bodies.

    def reply(self, status, payload):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        self.connection.settimeout(15)
        if self.path != "/recognize":
            self.reply(404, {"error": "NOT_FOUND"})
            return
        if not hmac.compare_digest(self.headers.get("Authorization", ""), "Bearer " + TOKEN):
            self.reply(401, {"error": "UNAUTHORIZED"})
            return
        if not SLOTS.acquire(blocking=False):
            self.reply(429, {"error": "BUSY"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 1 <= length <= 14_100_000:
                self.reply(413, {"error": "BODY_LIMIT"})
                return
            request = json.loads(self.rfile.read(length))
            content = base64.b64decode(request["contentBase64"], validate=True)
            if not 1 <= len(content) <= 10_485_760:
                self.reply(413, {"error": "FILE_LIMIT"})
                return
            self.reply(200, recognize(content, request["contentType"]))
        except subprocess.TimeoutExpired:
            self.reply(504, {"error": "OCR_TIMEOUT"})
        except (ValueError, KeyError, TypeError, OSError, subprocess.CalledProcessError,
                Image.DecompressionBombError, Image.DecompressionBombWarning):
            self.reply(422, {"error": "UNRECOGNIZABLE_RECEIPT"})
        finally:
            SLOTS.release()


if __name__ == "__main__":
    if len(TOKEN) < 24:
        raise SystemExit("OCR_SERVICE_TOKEN must contain at least 24 characters")
    ThreadingHTTPServer(("0.0.0.0", 8090), Handler).serve_forever()
