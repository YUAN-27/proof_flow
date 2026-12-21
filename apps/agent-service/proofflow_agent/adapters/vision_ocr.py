"""OpenAI-compatible Vision OCR adapter (e.g. DashScope qwen-vl-ocr)."""

import base64
import os
import re
from urllib.parse import urlparse

import httpx

from proofflow_agent.adapters.ocr import OcrResult, OcrUnavailableError
from proofflow_agent.adapters.ocr_quality import (
    VALID_MEDIA_TYPES,
    join_text,
    meaningful_char_count,
    render_pdf_pages,
)
from proofflow_agent.adapters.windows_ocr import clean_lines

_DEFAULT_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
_DEFAULT_MODEL = "qwen-vl-ocr"
_DEFAULT_PROMPT = (
    "Please output only the text content from the image without any additional descriptions or formatting."
)
_MAX_VISION_PDF_PAGES = 10
_BBOX_LINE = re.compile(r"^\s*\d+(?:\s*,\s*\d+){3,5}\s*$")
_FENCE = re.compile(r"^```[A-Za-z0-9_-]*\s*|\s*```$")


def _validate_base_url(url: str) -> str:
    cleaned = url.strip().rstrip("/")
    parsed = urlparse(cleaned)
    if parsed.scheme == "https" and parsed.netloc:
        return cleaned
    if parsed.scheme == "http" and parsed.hostname in {"127.0.0.1", "localhost"}:
        return cleaned
    raise ValueError("PROOFFLOW_VISION_BASE_URL must use https (or loopback http for tests)")


def _clean_vision_text(raw: str) -> str | None:
    stripped = _FENCE.sub("", raw.strip())
    lines = [line for line in clean_lines(stripped).splitlines() if not _BBOX_LINE.fullmatch(line)]
    joined = join_text(lines)
    if joined is None or meaningful_char_count(joined) == 0:
        return None
    return joined


class VisionOcr:
    def __init__(
        self,
        *,
        api_key: str | None = None,
        base_url: str | None = None,
        model: str | None = None,
        prompt: str | None = None,
        timeout: float | None = None,
        transport: httpx.BaseTransport | None = None,
    ) -> None:
        key = (api_key if api_key is not None else os.environ.get("PROOFFLOW_VISION_API_KEY", "")).strip()
        if not key:
            raise ValueError("PROOFFLOW_VISION_API_KEY is required for VisionOcr")
        self._api_key = key
        raw_url = base_url if base_url is not None else os.environ.get("PROOFFLOW_VISION_BASE_URL", _DEFAULT_BASE_URL)
        self._base_url = _validate_base_url(raw_url)
        self._model = (model if model is not None else os.environ.get("PROOFFLOW_VISION_MODEL", _DEFAULT_MODEL)).strip()
        if not self._model:
            raise ValueError("PROOFFLOW_VISION_MODEL must not be empty")
        self._prompt = (
            prompt if prompt is not None else os.environ.get("PROOFFLOW_VISION_PROMPT", _DEFAULT_PROMPT)
        ).strip() or _DEFAULT_PROMPT
        if timeout is None:
            env_timeout = os.environ.get("PROOFFLOW_VISION_TIMEOUT", "").strip()
            timeout = float(env_timeout) if env_timeout else 45.0
        self._timeout = timeout
        self._transport = transport

    def extract(self, content: bytes, *, media_type: str) -> OcrResult:
        if media_type not in VALID_MEDIA_TYPES:
            raise ValueError("Unexpected attachment type")
        if media_type == "application/pdf":
            pages = render_pdf_pages(content, timeout=self._timeout, max_pages=_MAX_VISION_PDF_PAGES)
            if pages is None:
                return OcrResult(None)
            parts = [text for page in pages if (text := self._extract_image(page, "image/png"))]
            return OcrResult(join_text(parts))
        return OcrResult(self._extract_image(content, media_type))

    def _extract_image(self, image_bytes: bytes, media_type: str) -> str | None:
        encoded = base64.b64encode(image_bytes).decode("ascii")
        payload = {
            "model": self._model,
            "messages": [
                {
                    "role": "user",
                    "content": [
                        {"type": "image_url", "image_url": {"url": f"data:{media_type};base64,{encoded}"}},
                        {"type": "text", "text": self._prompt},
                    ],
                }
            ],
            "temperature": 0,
        }
        url = f"{self._base_url}/chat/completions"
        try:
            with httpx.Client(timeout=self._timeout, transport=self._transport) as client:
                response = client.post(
                    url,
                    headers={"Authorization": f"Bearer {self._api_key}"},
                    json=payload,
                )
        except httpx.RequestError:
            raise OcrUnavailableError("Vision OCR service unavailable") from None
        if response.status_code != 200:
            raise OcrUnavailableError(f"Vision OCR returned status {response.status_code}")
        try:
            data = response.json()
            raw_content = data["choices"][0]["message"]["content"]
        except (ValueError, KeyError, IndexError, TypeError):
            raise OcrUnavailableError("Invalid Vision OCR response") from None
        if isinstance(raw_content, list):
            raw_text = "\n".join(
                str(part.get("text", "")) for part in raw_content if isinstance(part, dict) and part.get("type") == "text"
            )
        elif isinstance(raw_content, str):
            raw_text = raw_content
        else:
            return None
        return _clean_vision_text(raw_text)
