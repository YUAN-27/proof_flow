import subprocess
from pathlib import Path

import pytest

from proofflow_agent.adapters.ocr import OcrUnavailableError
from proofflow_agent.adapters.tesseract_ocr import TesseractOcr
from proofflow_agent.ocr import default_adapter

TSV_HEADER = "level\tpage_num\tblock_num\tpar_num\tline_num\tword_num\tleft\ttop\twidth\theight\tconf\ttext"


def _tsv(rows: list[tuple[int, int, int, float, str]]) -> str:
    body = [
        f"5\t1\t1\t{par}\t{line}\t{word}\t0\t0\t10\t10\t{conf}\t{text}"
        for par, line, word, conf, text in rows
    ]
    return "\n".join([TSV_HEADER, *body]) + "\n"


def test_tesseract_extracts_png_and_cleans_chinese_spacing(monkeypatch: pytest.MonkeyPatch) -> None:
    calls = []
    monkeypatch.setattr("shutil.which", lambda name: f"/usr/bin/{name}")
    tsv = _tsv([
        (1, 1, 1, 92.0, "购"),
        (1, 1, 2, 91.0, "买"),
        (1, 1, 3, 93.0, "记"),
        (1, 1, 4, 90.0, "录"),
        (1, 1, 5, 95.0, "ZX802"),
    ])

    def fake_run(cmd, **kwargs):
        calls.append((cmd, kwargs))
        return subprocess.CompletedProcess(cmd, 0, stdout=tsv.encode("utf-8"), stderr=b"")

    monkeypatch.setattr("subprocess.run", fake_run)
    adapter = TesseractOcr(langs="chi_sim+eng")
    result = adapter.extract(b"\x89PNG", media_type="image/png")

    assert result.text == "购买记录 ZX802"
    cmd, kwargs = calls[0]
    assert cmd == ["/usr/bin/tesseract", "stdin", "stdout", "-l", "chi_sim+eng", "--psm", "6", "tsv"]
    assert kwargs["input"] == b"\x89PNG"
    assert kwargs["shell"] is False


def test_tesseract_rejects_low_confidence_garbage(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr("shutil.which", lambda name: f"/usr/bin/{name}")
    noisy_tsv = _tsv([
        (1, 1, 1, 28.0, "a,"),
        (1, 2, 1, 42.0, "Is"),
        (1, 2, 2, 39.0, "oa"),
        (1, 3, 1, 41.0, "Monee"),
        (1, 3, 2, 36.0, "in"),
        (1, 3, 3, 44.0, "SD"),
        (1, 4, 1, 20.0, "Sex"),
    ])
    monkeypatch.setattr(
        "subprocess.run",
        lambda cmd, **kwargs: subprocess.CompletedProcess(cmd, 0, stdout=noisy_tsv.encode("utf-8"), stderr=b""),
    )
    adapter = TesseractOcr(langs="chi_sim+eng")
    assert adapter.extract(b"img", media_type="image/jpeg").text is None
    scored = adapter.extract_scored(b"img", media_type="image/jpeg")
    assert scored.reliable is False


def test_tesseract_renders_and_joins_pdf_pages(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr("shutil.which", lambda name: f"/usr/bin/{name}")
    outputs = iter([
        _tsv([(1, 1, 1, 90.0, "第"), (1, 1, 2, 91.0, "一"), (1, 1, 3, 92.0, "页"), (1, 1, 4, 95.0, "ZX802")]),
        _tsv([(1, 1, 1, 90.0, "第"), (1, 1, 2, 91.0, "二"), (1, 1, 3, 92.0, "页"), (1, 1, 4, 95.0, "ZX805")]),
    ])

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
        lambda cmd, **kwargs: subprocess.CompletedProcess(cmd, 0, stdout=(TSV_HEADER + "\n").encode("utf-8"), stderr=b""),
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
    monkeypatch.delenv("PROOFFLOW_OCR_FALLBACK", raising=False)
    monkeypatch.setattr("shutil.which", lambda name: "/usr/bin/tesseract")
    assert isinstance(default_adapter(), TesseractOcr)

    monkeypatch.setenv("PROOFFLOW_OCR_ENGINE", "invalid")
    with pytest.raises(ValueError):
        default_adapter()
