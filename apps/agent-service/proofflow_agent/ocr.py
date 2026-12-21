"""Run with python -m proofflow_agent.ocr --once, or omit --once to poll."""

import argparse
import logging
import os
from threading import Event
from uuid import UUID

import httpx
from pydantic import BaseModel, Field, ValidationError

from proofflow_agent.adapters.composite_ocr import CompositeOcr, RoutedOcr
from proofflow_agent.adapters.ocr import OcrAdapter, OcrResult
from proofflow_agent.adapters.rapid_ocr import RapidOcr
from proofflow_agent.adapters.tesseract_ocr import TesseractOcr
from proofflow_agent.adapters.vision_ocr import VisionOcr
from proofflow_agent.adapters.windows_ocr import WindowsOcr
from proofflow_agent.runtime.ocr_worker import (
    EvidenceVersion, OcrJobClaim, OcrJobClientUnavailableError, OcrWorker, OcrWorkerOutcome,
)


JOBS = "/internal/v1/ocr-jobs"


class Lease(BaseModel):
    jobId: UUID
    jobVersion: int = Field(strict=True, gt=0)
    evidenceVersionId: UUID


class OcrHttpClient:
    def __init__(self, client: httpx.Client):
        self._client = client

    def _request(self, method: str, path: str, **kwargs) -> httpx.Response:
        try:
            response = self._client.request(method, path, follow_redirects=False, **kwargs)
        except httpx.RequestError:
            raise OcrJobClientUnavailableError("Job service unavailable") from None
        if response.status_code in (401, 403):
            raise RuntimeError("OCR worker authentication failed")
        if response.status_code not in (200, 204, 409):
            raise OcrJobClientUnavailableError(f"Job service returned {response.status_code}")
        return response

    def claim_ocr_job(self) -> OcrJobClaim | None:
        response = self._request("POST", f"{JOBS}/claim")
        if response.status_code == 204:
            return None
        try:
            lease = Lease.model_validate_json(response.content)
        except ValidationError:
            raise OcrJobClientUnavailableError("Invalid OCR lease") from None
        return OcrJobClaim(str(lease.jobId), lease.jobVersion, str(lease.evidenceVersionId))

    def read_evidence_version(self, claim: OcrJobClaim) -> EvidenceVersion | None:
        response = self._request("GET", f"{JOBS}/{claim.job_id}/content",
                                 headers={"X-Job-Version": str(claim.job_version)})
        if response.status_code == 409:
            return None
        revision = response.headers.get("X-Evidence-Version-Id")
        media_type = response.headers.get("Content-Type", "").split(";")[0].strip().lower()
        if (revision != claim.evidence_version_id or not 0 < len(response.content) <= 10 * 1024 * 1024
                or media_type not in {"image/png", "image/jpeg", "application/pdf"}):
            raise OcrJobClientUnavailableError("Unexpected OCR content")
        return EvidenceVersion(revision, response.content, media_type)

    def submit_ocr_result(self, claim: OcrJobClaim, result: OcrResult) -> bool:
        response = self._request("POST", f"{JOBS}/{claim.job_id}/complete", json={
            "jobVersion": claim.job_version, "evidenceVersionId": claim.evidence_version_id, "text": result.text,
        })
        if response.status_code == 200:
            raise OcrJobClientUnavailableError("Unexpected completion response")
        return response.status_code == 204


def default_adapter() -> OcrAdapter:
    engine = os.environ.get("PROOFFLOW_OCR_ENGINE", "").strip().lower()
    if engine == "windows":
        primary: OcrAdapter = WindowsOcr()
    elif engine == "tesseract":
        primary = TesseractOcr()
    elif engine == "rapidocr":
        primary = RapidOcr()
    elif engine == "vision":
        primary = VisionOcr()
    elif engine:
        raise ValueError(f"Unsupported PROOFFLOW_OCR_ENGINE: {engine}")
    else:
        primary = WindowsOcr() if os.name == "nt" else TesseractOcr()

    fallback = os.environ.get("PROOFFLOW_OCR_FALLBACK", "").strip().lower()
    if not fallback:
        return primary
    if fallback == "vision" and not isinstance(primary, VisionOcr):
        return CompositeOcr(primary, VisionOcr())
    if fallback == "vision-by-type" and not isinstance(primary, VisionOcr):
        vision = VisionOcr()
        return RoutedOcr(
            default=CompositeOcr(primary, vision),
            routes={"image/jpeg": CompositeOcr(vision, primary)},
        )
    raise ValueError(f"Unsupported PROOFFLOW_OCR_FALLBACK: {fallback}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--once", action="store_true")
    args = parser.parse_args()
    token = os.environ["PROOFFLOW_WORKER_TOKEN"]
    with httpx.Client(base_url=os.environ["PROOFFLOW_BUSINESS_URL"], timeout=12,
                      headers={"Authorization": f"Bearer {token}"}) as client:
        worker = OcrWorker(OcrHttpClient(client), default_adapter())
        if args.once:
            outcome = worker.run_once()
            print(outcome.name)
            if outcome == OcrWorkerOutcome.RETRY_PENDING:
                raise SystemExit(1)
        else:
            logging.basicConfig(level=logging.WARNING)
            worker.run(Event())


if __name__ == "__main__":
    main()
