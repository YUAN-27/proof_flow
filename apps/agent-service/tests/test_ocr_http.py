import json
import os
from uuid import uuid4

import httpx
import pytest

from proofflow_agent.adapters.ocr import OcrResult
from proofflow_agent.adapters.windows_ocr import WindowsOcr, clean_lines
from proofflow_agent.ocr import JOBS, OcrHttpClient
from proofflow_agent.runtime.ocr_worker import OcrJobClaim, OcrJobClientUnavailableError


@pytest.mark.parametrize("stale", [False, True])
def test_ocr_http_roundtrip(stale):
    job, revision = str(uuid4()), str(uuid4())

    def respond(request):
        if request.url.path == JOBS + "/claim":
            return httpx.Response(200, json={"jobId": job, "jobVersion": 4, "evidenceVersionId": revision})
        if request.method == "GET":
            assert request.url.path == f"{JOBS}/{job}/content"
            assert request.headers["X-Job-Version"] == "4"
            return httpx.Response(200, content=b"image", headers={
                "Content-Type": "image/png", "X-Evidence-Version-Id": revision,
            })
        assert request.url.path == f"{JOBS}/{job}/complete"
        assert json.loads(request.content) == {"jobVersion": 4, "evidenceVersionId": revision, "text": None}
        return httpx.Response(409 if stale else 204)

    with httpx.Client(base_url="http://test", transport=httpx.MockTransport(respond)) as client:
        api = OcrHttpClient(client)
        claim = api.claim_ocr_job()
        assert claim == OcrJobClaim(job, 4, revision)
        assert api.read_evidence_version(claim).content == b"image"
        assert api.submit_ocr_result(claim, OcrResult(None)) is not stale


def test_invalid_binding_is_not_recognized():
    def respond(request):
        return httpx.Response(200, content=b"image", headers={"Content-Type": "image/png"})

    with httpx.Client(base_url="http://test", transport=httpx.MockTransport(respond)) as client:
        with pytest.raises(OcrJobClientUnavailableError):
            OcrHttpClient(client).read_evidence_version(OcrJobClaim(str(uuid4()), 2, str(uuid4())))


def test_only_chinese_word_separators_are_normalized():
    assert clean_lines(" 订 单 序 列 号 为 SNI 23\r\n\r\n其 他 ") == "订单序列号为 SNI 23\n其他"


@pytest.mark.skipif(os.environ.get("PROOFFLOW_TEST_WINDOWS_OCR") != "1", reason="needs Windows OCR")
def test_recognize_pdf_locally():
    # Minimal one-page PDF with an embedded text drawing command, rasterized by Windows.
    drawing = b"BT /F 42 Tf 40 140 Td (ZX802) Tj ET"
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 300] /Resources << /Font << /F 4 0 R >> >> /Contents 5 0 R >>",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        b"<< /Length %d >>\nstream\n%s\nendstream" % (len(drawing), drawing),
    ]
    pdf = b"%PDF-1.4\n"
    offsets = []
    for number, obj in enumerate(objects, 1):
        offsets.append(len(pdf))
        pdf += b"%d 0 obj\n%s\nendobj\n" % (number, obj)
    xref = len(pdf)
    pdf += b"xref\n0 6\n0000000000 65535 f \n"
    pdf += b"".join(b"%010d 00000 n \n" % offset for offset in offsets)
    pdf += b"trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n%d\n" % xref + b"%%EOF\n"
    result = WindowsOcr().extract(pdf, media_type="application/pdf")
    assert result.text and "ZX802" in result.text.replace(" ", "")
