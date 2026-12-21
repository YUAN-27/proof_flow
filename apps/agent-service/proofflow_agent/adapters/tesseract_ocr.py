"""Offline Linux/POSIX OCR using Tesseract TSV confidence output (and pdftoppm for PDF)."""

import os
import re
import shutil
import subprocess
from collections import defaultdict

from proofflow_agent.adapters.ocr import OcrResult, OcrUnavailableError
from proofflow_agent.adapters.ocr_quality import (
    VALID_MEDIA_TYPES,
    ScoredLine,
    ScoredOcrResult,
    is_reliable_ocr,
    join_text,
    meaningful_char_count,
    render_pdf_pages,
)
from proofflow_agent.adapters.windows_ocr import clean_lines

_VALID_LANGS = re.compile(r"^[A-Za-z0-9_+-]+$")
_MIN_WORD_CONF = 35.0
_DEFAULT_MIN_AVG_CONF = 0.65


def _parse_tsv_lines(tsv_output: str) -> list[ScoredLine]:
    grouped: dict[tuple[str, str, str, str], list[tuple[str, float]]] = defaultdict(list)
    for row_index, raw_line in enumerate(tsv_output.splitlines()):
        if row_index == 0 or not raw_line.strip():
            continue
        cols = raw_line.split("\t", 11)
        if len(cols) < 12 or cols[0] != "5":
            continue
        text = cols[11].strip()
        if not text:
            continue
        try:
            conf = float(cols[10])
        except ValueError:
            continue
        if conf < 0:
            continue
        key = (cols[1], cols[2], cols[3], cols[4])
        grouped[key].append((text, conf))

    lines: list[ScoredLine] = []
    for words in grouped.values():
        kept = [(word, conf) for word, conf in words if conf >= _MIN_WORD_CONF]
        if not kept:
            continue
        line_text = clean_lines(" ".join(word for word, _ in kept))
        if not line_text or meaningful_char_count(line_text) == 0:
            continue
        avg_conf = sum(conf for _, conf in kept) / (len(kept) * 100.0)
        lines.append(ScoredLine(line_text, avg_conf))
    return lines


class TesseractOcr:
    def __init__(
        self,
        *,
        langs: str | None = None,
        timeout: float = 75.0,
        min_avg_conf: float | None = None,
    ) -> None:
        resolved = (langs if langs is not None else os.environ.get("PROOFFLOW_OCR_LANGS", "chi_sim+eng")).strip()
        if not resolved or not _VALID_LANGS.fullmatch(resolved):
            raise ValueError("PROOFFLOW_OCR_LANGS must contain valid Tesseract language codes")
        self._langs = resolved
        self._timeout = timeout
        if min_avg_conf is None:
            env_conf = os.environ.get("PROOFFLOW_OCR_MIN_CONF", "").strip()
            min_avg_conf = float(env_conf) if env_conf else _DEFAULT_MIN_AVG_CONF
        self._min_avg_conf = min_avg_conf
        self._tesseract = shutil.which("tesseract")
        if not self._tesseract:
            raise OcrUnavailableError("tesseract binary not found on PATH")

    def extract(self, content: bytes, *, media_type: str) -> OcrResult:
        scored = self.extract_scored(content, media_type=media_type)
        return scored.result if scored.reliable else OcrResult(None)

    def extract_scored(self, content: bytes, *, media_type: str) -> ScoredOcrResult:
        if media_type not in VALID_MEDIA_TYPES:
            raise ValueError("Unexpected attachment type")
        if media_type == "application/pdf":
            pages = render_pdf_pages(content, timeout=self._timeout)
            if pages is None:
                return ScoredOcrResult(OcrResult(None), False, None)
            lines: list[ScoredLine] = []
            for page in pages:
                lines.extend(_parse_tsv_lines(self._run_tesseract_tsv(page)))
        else:
            lines = _parse_tsv_lines(self._run_tesseract_tsv(content))
        reliable, confidence = is_reliable_ocr(lines, min_avg_conf=self._min_avg_conf)
        text = join_text([line.text for line in lines])
        return ScoredOcrResult(OcrResult(text), reliable and text is not None, confidence)

    def _run_tesseract_tsv(self, image_bytes: bytes) -> str:
        try:
            # PSM 6 keeps horizontal label-value lines together on Chinese cards and receipts.
            process = subprocess.run(
                [self._tesseract, "stdin", "stdout", "-l", self._langs, "--psm", "6", "tsv"],
                input=image_bytes, capture_output=True, timeout=self._timeout, shell=False,
            )
        except (OSError, subprocess.TimeoutExpired):
            raise OcrUnavailableError("Tesseract OCR unavailable") from None
        if process.returncode:
            raise OcrUnavailableError(f"Tesseract exited with status {process.returncode}")
        return process.stdout.decode("utf-8", errors="replace")
