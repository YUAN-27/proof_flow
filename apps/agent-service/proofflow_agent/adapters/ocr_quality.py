"""Shared OCR quality filtering, PDF rendering, and scored-line helpers."""

from dataclasses import dataclass
import re
import shutil
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory
from typing import Protocol

from proofflow_agent.adapters.ocr import OcrResult, OcrUnavailableError

VALID_MEDIA_TYPES = frozenset({"image/png", "image/jpeg", "application/pdf"})
MAX_TEXT_BYTES = 512_000
MAX_PDF_PAGES = 20

_MEANINGFUL_CHAR = re.compile(r"[\u3400-\u9fffA-Za-z0-9]")


@dataclass(frozen=True, slots=True)
class ScoredLine:
    text: str
    confidence: float


@dataclass(frozen=True, slots=True)
class ScoredOcrResult:
    result: OcrResult
    reliable: bool
    confidence: float | None = None


class ScoredOcrAdapter(Protocol):
    def extract_scored(self, content: bytes, *, media_type: str) -> ScoredOcrResult: ...


def meaningful_char_count(text: str) -> int:
    return len(_MEANINGFUL_CHAR.findall(text))


def is_reliable_ocr(
    lines: list[ScoredLine],
    *,
    min_avg_conf: float = 0.72,
    min_line_conf: float = 0.55,
    min_chars: int = 4,
    min_good_line_ratio: float = 0.7,
) -> tuple[bool, float | None]:
    non_empty = [line for line in lines if meaningful_char_count(line.text) > 0]
    if not non_empty:
        return False, None
    total_chars = sum(meaningful_char_count(line.text) for line in non_empty)
    weighted_conf = sum(line.confidence * meaningful_char_count(line.text) for line in non_empty) / total_chars
    good_lines = sum(1 for line in non_empty if line.confidence >= min_line_conf)
    good_ratio = good_lines / len(non_empty)
    reliable = (
        total_chars >= min_chars
        and weighted_conf >= min_avg_conf
        and good_ratio >= min_good_line_ratio
    )
    return reliable, weighted_conf


def join_text(lines: list[str]) -> str | None:
    text = "\n".join(line for line in lines if line)
    return text if 0 < len(text.encode("utf-8")) <= MAX_TEXT_BYTES else None


def render_pdf_pages(pdf_bytes: bytes, *, timeout: float, max_pages: int = MAX_PDF_PAGES) -> list[bytes] | None:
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
                [pdftoppm, "-png", "-r", "200", "-l", str(max_pages), str(source), str(prefix)],
                capture_output=True, timeout=timeout, shell=False,
            )
        except (OSError, subprocess.TimeoutExpired):
            raise OcrUnavailableError("PDF rendering unavailable") from None
        if render.returncode:
            return None
        pages = sorted(
            root.glob("page-*.png"),
            key=lambda path: int(path.stem.rsplit("-", 1)[1]),
        )
        return [page.read_bytes() for page in pages]
