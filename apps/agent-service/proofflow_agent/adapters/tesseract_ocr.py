"""Offline Linux/POSIX OCR using Tesseract (and pdftoppm for PDF attachments)."""

import os
import re
import shutil
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory

from proofflow_agent.adapters.ocr import OcrResult, OcrUnavailableError
from proofflow_agent.adapters.windows_ocr import clean_lines

_VALID_MEDIA_TYPES = frozenset({"image/png", "image/jpeg", "application/pdf"})
_VALID_LANGS = re.compile(r"^[A-Za-z0-9_+-]+$")
_MAX_PDF_PAGES = 20
_MAX_TEXT_BYTES = 512_000


class TesseractOcr:
    def __init__(self, *, langs: str | None = None, timeout: float = 75.0) -> None:
        resolved = (langs if langs is not None else os.environ.get("PROOFFLOW_OCR_LANGS", "chi_sim+eng")).strip()
        if not resolved or not _VALID_LANGS.fullmatch(resolved):
            raise ValueError("PROOFFLOW_OCR_LANGS must contain valid Tesseract language codes")
        self._langs = resolved
        self._timeout = timeout
        self._tesseract = shutil.which("tesseract")
        if not self._tesseract:
            raise OcrUnavailableError("tesseract binary not found on PATH")

    def extract(self, content: bytes, *, media_type: str) -> OcrResult:
        if media_type not in _VALID_MEDIA_TYPES:
            raise ValueError("Unexpected attachment type")
        if media_type == "application/pdf":
            raw = self._extract_pdf(content)
        else:
            raw = self._run_tesseract_stdin(content)
        text = clean_lines(raw)
        return OcrResult(text if 0 < len(text.encode("utf-8")) <= _MAX_TEXT_BYTES else None)

    def _run_tesseract_stdin(self, image_bytes: bytes) -> str:
        try:
            # PSM 6 keeps horizontal label-value lines together on Chinese cards and receipts.
            process = subprocess.run(
                [self._tesseract, "stdin", "stdout", "-l", self._langs, "--psm", "6", "quiet"],
                input=image_bytes, capture_output=True, timeout=self._timeout, shell=False,
            )
        except (OSError, subprocess.TimeoutExpired):
            raise OcrUnavailableError("Tesseract OCR unavailable") from None
        if process.returncode:
            raise OcrUnavailableError(f"Tesseract exited with status {process.returncode}")
        return process.stdout.decode("utf-8", errors="replace")

    def _extract_pdf(self, pdf_bytes: bytes) -> str:
        pdftoppm = shutil.which("pdftoppm")
        if not pdftoppm:
            raise OcrUnavailableError("pdftoppm binary not found on PATH")
        with TemporaryDirectory(prefix="proofflow-ocr-") as tmp:
            root = Path(tmp)
            source = root / "input.pdf"
            source.write_bytes(pdf_bytes)
            prefix = root / "page"
            try:
                render = subprocess.run(
                    [pdftoppm, "-png", "-r", "200", "-l", str(_MAX_PDF_PAGES), str(source), str(prefix)],
                    capture_output=True, timeout=self._timeout, shell=False,
                )
            except (OSError, subprocess.TimeoutExpired):
                raise OcrUnavailableError("PDF rendering unavailable") from None
            if render.returncode:
                return ""
            pages = sorted(
                root.glob("page-*.png"),
                key=lambda path: int(path.stem.rsplit("-", 1)[1]),
            )
            return "\n".join(self._run_tesseract_stdin(page.read_bytes()) for page in pages)
