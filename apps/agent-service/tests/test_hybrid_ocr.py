import json
import subprocess
from pathlib import Path

import httpx
import pytest

from proofflow_agent.adapters.composite_ocr import CompositeOcr, RoutedOcr
from proofflow_agent.adapters.ocr import OcrResult, OcrUnavailableError
from proofflow_agent.adapters.rapid_ocr import RapidOcr
from proofflow_agent.adapters.vision_ocr import VisionOcr
from proofflow_agent.ocr import default_adapter


def test_rapid_ocr_extracts_reliable_text_and_filters_noise() -> None:
    reliable_engine = lambda _data: (
        [
            [[[0, 0], [1, 0], [1, 1], [0, 1]], "CMIIT ID: 2018DJ6457", 0.96],
            [[[0, 0], [1, 0], [1, 1], [0, 1]], "M/N: MR0075", 0.93],
        ],
        [0.1],
    )
    adapter = RapidOcr(engine=reliable_engine)
    assert adapter.extract(b"img", media_type="image/jpeg").text == "CMIIT ID: 2018DJ6457\nM/N: MR0075"

    noisy_engine = lambda _data: (
        [
            [[[0, 0], [1, 0], [1, 1], [0, 1]], "a,", 0.35],
            [[[0, 0], [1, 0], [1, 1], [0, 1]], "Monee in SD", 0.58],
        ],
        [0.1],
    )
    noisy = RapidOcr(engine=noisy_engine)
    assert noisy.extract(b"img", media_type="image/jpeg").text is None
    assert noisy.extract_scored(b"img", media_type="image/jpeg").reliable is False


def test_rapid_ocr_handles_pdf_and_errors(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr("shutil.which", lambda name: f"/usr/bin/{name}")

    def fake_run(cmd, **kwargs):
        prefix = Path(cmd[-1])
        prefix.with_name("page-1.png").write_bytes(b"p1")
        prefix.with_name("page-2.png").write_bytes(b"p2")
        return subprocess.CompletedProcess(cmd, 0, stdout=b"", stderr=b"")

    monkeypatch.setattr("subprocess.run", fake_run)
    adapter = RapidOcr(engine=lambda raw: ([[[], f"PAGE {raw.decode()}", 0.95]], [0.1]))
    assert adapter.extract(b"%PDF", media_type="application/pdf").text == "PAGE p1\nPAGE p2"

    failing = RapidOcr(engine=lambda _raw: (_ for _ in ()).throw(RuntimeError("boom")))
    with pytest.raises(OcrUnavailableError):
        failing.extract(b"img", media_type="image/png")


def test_vision_ocr_posts_openai_compatible_request_and_cleans_text() -> None:
    seen = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen["url"] = str(request.url)
        seen["auth"] = request.headers.get("Authorization")
        seen["body"] = json.loads(request.content)
        return httpx.Response(
            200,
            json={"choices": [{"message": {"content": "```\nCMIIT ID: 2018DJ6457\nM/N: MR0075\n238,152,275,79,40\n```"}}]},
        )

    adapter = VisionOcr(
        api_key="test-key",
        base_url="https://dashscope.aliyuncs.com/compatible-mode/v1",
        model="qwen-vl-ocr",
        transport=httpx.MockTransport(handler),
    )
    result = adapter.extract(b"jpeg-bytes", media_type="image/jpeg")

    assert result.text == "CMIIT ID: 2018DJ6457\nM/N: MR0075"
    assert seen["url"] == "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
    assert seen["auth"] == "Bearer test-key"
    assert seen["body"]["model"] == "qwen-vl-ocr"
    assert seen["body"]["messages"][0]["content"][0]["image_url"]["url"].startswith("data:image/jpeg;base64,")


def test_vision_ocr_rejects_bbox_only_and_handles_http_errors() -> None:
    bbox_only = VisionOcr(
        api_key="test-key",
        transport=httpx.MockTransport(
            lambda _req: httpx.Response(200, json={"choices": [{"message": {"content": "238,152,275,79,40\n278,276,393,79,31"}}]})
        ),
    )
    assert bbox_only.extract(b"img", media_type="image/png").text is None

    err = VisionOcr(
        api_key="test-key",
        transport=httpx.MockTransport(lambda _req: httpx.Response(503, text="secret error body")),
    )
    with pytest.raises(OcrUnavailableError, match="503") as exc_info:
        err.extract(b"img", media_type="image/png")
    assert "secret" not in str(exc_info.value)

    with pytest.raises(ValueError):
        VisionOcr(api_key="test-key", base_url="http://example.com/v1")


def test_composite_ocr_skips_fallback_when_primary_reliable() -> None:
    fallback_called = False

    class FakeFallback:
        def extract(self, content: bytes, *, media_type: str) -> OcrResult:
            nonlocal fallback_called
            fallback_called = True
            return OcrResult("FROM_VLM")

    primary = RapidOcr(engine=lambda _raw: ([[[], "ORDER ZX802", 0.96]], [0.1]))
    composite = CompositeOcr(primary, FakeFallback())
    assert composite.extract(b"img", media_type="image/png").text == "ORDER ZX802"
    assert fallback_called is False


def test_composite_ocr_falls_back_on_low_conf_or_error() -> None:
    class FakeFallback:
        def extract(self, content: bytes, *, media_type: str) -> OcrResult:
            return OcrResult("M/N: MR0075")

    low_conf = RapidOcr(engine=lambda _raw: ([[[], "Monee in SD", 0.55]], [0.1]))
    assert CompositeOcr(low_conf, FakeFallback()).extract(b"img", media_type="image/jpeg").text == "M/N: MR0075"

    broken = RapidOcr(engine=lambda _raw: (_ for _ in ()).throw(RuntimeError("down")))
    assert CompositeOcr(broken, FakeFallback()).extract(b"img", media_type="image/jpeg").text == "M/N: MR0075"


def test_default_adapter_selects_vision_fallback(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("PROOFFLOW_OCR_ENGINE", "tesseract")
    monkeypatch.setenv("PROOFFLOW_OCR_FALLBACK", "vision")
    monkeypatch.setenv("PROOFFLOW_VISION_API_KEY", "test-key")
    monkeypatch.setattr("shutil.which", lambda name: "/usr/bin/tesseract")
    adapter = default_adapter()
    assert isinstance(adapter, CompositeOcr)

    monkeypatch.setenv("PROOFFLOW_OCR_FALLBACK", "vision-by-type")
    routed = default_adapter()
    assert isinstance(routed, RoutedOcr)

    monkeypatch.setenv("PROOFFLOW_OCR_FALLBACK", "unknown")
    with pytest.raises(ValueError):
        default_adapter()


def test_routed_ocr_prefers_vision_for_jpeg_and_local_for_png_pdf() -> None:
    calls: list[tuple[str, str]] = []

    class FakeLocal:
        def extract(self, content: bytes, *, media_type: str) -> OcrResult:
            calls.append(("local", media_type))
            return OcrResult("LOCAL_TEXT")

    class FakeVision:
        def __init__(self, fail: bool = False) -> None:
            self._fail = fail

        def extract(self, content: bytes, *, media_type: str) -> OcrResult:
            calls.append(("vision", media_type))
            if self._fail:
                raise OcrUnavailableError("down")
            return OcrResult("VISION_TEXT")

    routed = RoutedOcr(
        default=CompositeOcr(FakeLocal(), FakeVision()),
        routes={"image/jpeg": CompositeOcr(FakeVision(), FakeLocal())},
    )
    assert routed.extract(b"jpg", media_type="image/jpeg").text == "VISION_TEXT"
    assert routed.extract(b"png", media_type="image/png").text == "LOCAL_TEXT"
    assert routed.extract(b"pdf", media_type="application/pdf").text == "LOCAL_TEXT"
    assert calls == [
        ("vision", "image/jpeg"),
        ("local", "image/png"),
        ("local", "application/pdf"),
    ]

    degraded = RoutedOcr(
        default=CompositeOcr(FakeLocal(), FakeVision(fail=True)),
        routes={"image/jpeg": CompositeOcr(FakeVision(fail=True), FakeLocal())},
    )
    assert degraded.extract(b"jpg", media_type="image/jpeg").text == "LOCAL_TEXT"
