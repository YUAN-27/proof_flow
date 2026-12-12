import logging
from dataclasses import dataclass
from enum import Enum, auto
from threading import Event
from typing import Protocol

from proofflow_agent.adapters.ocr import OcrAdapter, OcrResult, OcrUnavailableError

logger = logging.getLogger(__name__)


@dataclass(frozen=True, slots=True)
class OcrJobClaim:
    job_id: str
    job_version: int
    evidence_version_id: str


@dataclass(frozen=True, slots=True)
class EvidenceVersion:
    evidence_version_id: str
    content: bytes
    media_type: str


class OcrJobClientUnavailableError(Exception):
    """The client temporarily could not confirm a task service operation."""


class OcrJobClient(Protocol):
    """Task service client. Temporary failures raise OcrJobClientUnavailableError."""

    def claim_ocr_job(self) -> OcrJobClaim | None:
        """Claim one extraction job with its current lease version."""
        ...

    def read_evidence_version(self, claim: OcrJobClaim) -> EvidenceVersion | None:
        """Read the bound evidence version. Return None if the claim is stale."""
        ...

    def submit_ocr_result(self, claim: OcrJobClaim, result: OcrResult) -> bool:
        """Submit using the job and evidence versions. Return False for a stale claim."""
        ...


class OcrWorkerOutcome(Enum):
    IDLE = auto()
    SUBMITTED = auto()
    STALE_CLAIM = auto()
    RETRY_PENDING = auto()


class OcrWorker:
    def __init__(self, client: OcrJobClient, adapter: OcrAdapter) -> None:
        self._client = client
        self._adapter = adapter

    def run_once(self) -> OcrWorkerOutcome:
        try:
            claim = self._client.claim_ocr_job()
            if claim is None:
                return OcrWorkerOutcome.IDLE

            evidence = self._client.read_evidence_version(claim)
            if evidence is None:
                return OcrWorkerOutcome.STALE_CLAIM
            if evidence.evidence_version_id != claim.evidence_version_id:
                raise ValueError("Task client returned a different evidence version")

            result = self._adapter.extract(evidence.content, media_type=evidence.media_type)
            if self._client.submit_ocr_result(claim, result):
                return OcrWorkerOutcome.SUBMITTED
            return OcrWorkerOutcome.STALE_CLAIM
        except (OcrJobClientUnavailableError, OcrUnavailableError) as error:
            # The task service can reclaim an unfinished job after its lease expires.
            logger.warning("Temporary OCR worker failure (%s)", type(error).__name__)
            return OcrWorkerOutcome.RETRY_PENDING

    def run(self, stop: Event, *, poll_interval: float = 1.0) -> None:
        """Poll until stopped, finishing any job already in progress."""
        if poll_interval <= 0:
            raise ValueError("poll_interval must be positive")

        while not stop.is_set():
            if self.run_once() is not OcrWorkerOutcome.SUBMITTED:
                stop.wait(poll_interval)
