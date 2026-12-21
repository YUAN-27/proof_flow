"""Offline deep-learning OCR powered by RapidOCR (PaddleOCR ONNX runtime)."""

import os
from collections.abc import Callable
from typing import Any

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

_DEFAULT_MIN_AVG_CONF = 0.75
_MIN_LINE_CONF = 0.50


def _load_rapidocr_engine() -> Callable[[bytes], tuple[list[Any] | None, Any]]:
    try:
        from rapidocr_onnxruntime import RapidOCR  # type: ignore[import-not-found]
    except ImportError as error:
        raise OcrUnavailableError("rapidocr_onnxruntime is not installed") from error
    return RapidOCR()


def _parse_rapidocr_items(items: list[Any] | None) -> list[ScoredLine]:
    if not items:
        return []
    lines: list[ScoredLine] = []
    for item in items:
        if not isinstance(item, (list, tuple)) or len(item) < 3:
            continue
        raw_text = str(item[1])
        try:
            score = float(item[2])
        except (TypeError, ValueError):
            continue
        if score < _MIN_LINE_CONF:
            continue
        text = clean_lines(raw_text)
        if not text or meaningful_char_count(text) == 0:
            continue
        lines.append(ScoredLine(text, min(max(score, 0.0), 1.0)))
    return lines


class RapidOcr:
    def __init__(
        self,
        *,
        engine: Callable[[bytes], tuple[list[Any] | None, Any]] | None = None,
        timeout: float = 75.0,
        min_avg_conf: float | None = None,
    ) -> None:
        self._engine = engine if engine is not None else _load_rapidocr_engine()
        self._timeout = timeout
        if min_avg_conf is None:
            env_conf = os.environ.get("PROOFFLOW_OCR_MIN_CONF", "").strip()
            min_avg_conf = float(env_conf) if env_conf else _DEFAULT_MIN_AVG_CONF
        self._min_avg_conf = min_avg_conf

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
                lines.extend(self._run_image(page))
        else:
            lines = self._run_image(content)
        reliable, confidence = is_reliable_ocr(lines, min_avg_conf=self._min_avg_conf)
        text = join_text([line.text for line in lines])
        return ScoredOcrResult(OcrResult(text), reliable and text is not None, confidence)

    def _run_image(self, image_bytes: bytes) -> list[ScoredLine]:
        try:
            items, _ = self._engine(image_bytes)
        except OcrUnavailableError:
            raise
        except Exception:
            raise OcrUnavailableError("RapidOCR extraction failed") from None
        return _parse_rapidocr_items(items)
