import subprocess
from pathlib import Path

import pytest

from proofflow_agent.adapters.ocr import OcrUnavailableError
from proofflow_agent.adapters.tesseract_ocr import TesseractOcr
from proofflow_agent.ocr import default_adapter


def test_tesseract_extracts_png_and_cleans_chinese_spacing(monkeypatch: pytest.MonkeyPatch) -> None:
    calls = []
    monkeypatch.setattr("shutil.which", lambda name: f"/usr/bin/{name}")

    def fake_run(cmd, **kwargs):
        calls.append((cmd, kwargs))
        return subprocess.CompletedProcess(cmd, 0, stdout="购 买 记 录 机 身 码 为 ZX802\n\n".encode("utf-8"), stderr=b"")

    monkeypatch.setattr("subprocess.run", fake_run)
    adapter = TesseractOcr(langs="chi_sim+eng")
    result = adapter.extract(b"\x89PNG", media_type="image/png")

    assert result.text == "购买记录机身码为 ZX802"
    cmd, kwargs = calls[0]
    assert cmd == ["/usr/bin/tesseract", "stdin", "stdout", "-l", "chi_sim+eng", "--psm", "6", "quiet"]
    assert kwargs["input"] == b"\x89PNG"
    assert kwargs["shell"] is False


def test_tesseract_renders_and_joins_pdf_pages(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr("shutil.which", lambda name: f"/usr/bin/{name}")
    outputs = iter(["第 一 页 ZX802", "第 二 页 ZX805"])

    def fake_run(cmd, **kwargs):
        if cmd[0].endswith("pdftoppm"):
            prefix = Path(cmd[-1])
            prefix.with_name("page-1.png").write_bytes(b"png1")
            prefix.with_name("page-2.png").write_bytes(b"png2")
            return subprocess.CompletedProcess(cmd, 0, stdout=b"", stderr=b"")
        return subprocess.CompletedProcess(cmd, 0, stdout=next(outputs).encode("utf-8"), stderr=b"")

    monkeypatch.setattr("subprocess.run", fake_run)
    result = TesseractOcr(langs="chi_sim+eng").extract(b"%PDF-1.4", media_type="application/pdf")
    assert result.text == "第一页 ZX802\n第二页 ZX805"


def test_tesseract_handles_blank_and_errors(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr("shutil.which", lambda name: f"/usr/bin/{name}")
    monkeypatch.setattr(
        "subprocess.run",
        lambda cmd, **kwargs: subprocess.CompletedProcess(cmd, 0, stdout=b"   \n", stderr=b""),
    )
    assert TesseractOcr().extract(b"img", media_type="image/jpeg").text is None

    monkeypatch.setattr(
        "subprocess.run",
        lambda cmd, **kwargs: subprocess.CompletedProcess(cmd, 1, stdout=b"", stderr=b"boom"),
    )
    with pytest.raises(OcrUnavailableError):
        TesseractOcr().extract(b"img", media_type="image/png")

    with pytest.raises(ValueError):
        TesseractOcr().extract(b"x", media_type="text/plain")

    with pytest.raises(ValueError):
        TesseractOcr(langs="chi_sim;rm -rf /")


def test_default_adapter_selects_tesseract_when_requested(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("PROOFFLOW_OCR_ENGINE", "tesseract")
    monkeypatch.setattr("shutil.which", lambda name: "/usr/bin/tesseract")
    assert isinstance(default_adapter(), TesseractOcr)

    monkeypatch.setenv("PROOFFLOW_OCR_ENGINE", "invalid")
    with pytest.raises(ValueError):
        default_adapter()
