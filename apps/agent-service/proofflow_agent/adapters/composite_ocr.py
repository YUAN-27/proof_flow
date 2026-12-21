"""Composite OCR: try local OCR first, fall back to VLM only when unreadable or low-confidence."""

import logging

from proofflow_agent.adapters.ocr import OcrAdapter, OcrResult, OcrUnavailableError

logger = logging.getLogger(__name__)


class CompositeOcr:
    def __init__(self, primary: OcrAdapter, fallback: OcrAdapter) -> None:
        self._primary = primary
        self._fallback = fallback

    def extract(self, content: bytes, *, media_type: str) -> OcrResult:
        try:
            if hasattr(self._primary, "extract_scored"):
                scored = self._primary.extract_scored(content, media_type=media_type)
                if scored.reliable and scored.result.text is not None:
                    return scored.result
                logger.info(
                    "Local OCR unreliable (conf=%s); falling back to %s",
                    f"{scored.confidence:.2f}" if scored.confidence is not None else "none",
                    type(self._fallback).__name__,
                )
            else:
                result = self._primary.extract(content, media_type=media_type)
                if result.text is not None:
                    return result
        except OcrUnavailableError as error:
            logger.warning("Primary OCR failed (%s); falling back to %s", type(error).__name__, type(self._fallback).__name__)

        return self._fallback.extract(content, media_type=media_type)


class RoutedOcr:
    """Dispatch extraction to a media-type-specific adapter (e.g. JPEG photos -> VLM first)."""

    def __init__(self, default: OcrAdapter, routes: dict[str, OcrAdapter]) -> None:
        self._default = default
        self._routes = dict(routes)

    def extract(self, content: bytes, *, media_type: str) -> OcrResult:
        adapter = self._routes.get(media_type, self._default)
        return adapter.extract(content, media_type=media_type)
