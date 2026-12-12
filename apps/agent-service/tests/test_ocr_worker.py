from dataclasses import replace
from threading import Event
from unittest.mock import Mock, call, create_autospec

import pytest

from proofflow_agent.adapters.ocr import OcrAdapter, OcrResult, OcrUnavailableError
from proofflow_agent.runtime.ocr_worker import (
    EvidenceVersion,
    OcrJobClaim,
    OcrJobClient,
    OcrJobClientUnavailableError,
    OcrWorker,
    OcrWorkerOutcome,
)

CLAIM = OcrJobClaim(job_id="job-1", job_version=4, evidence_version_id="evidence-v2")
EVIDENCE = EvidenceVersion(CLAIM.evidence_version_id, b"P1\n2 2\n1 0\n0 1\n", "image/x-portable-bitmap")


@pytest.fixture
def worker_dependencies():
    client = create_autospec(OcrJobClient, instance=True)
    adapter = create_autospec(OcrAdapter, instance=True)
    client.claim_ocr_job.return_value = CLAIM
    client.read_evidence_version.return_value = EVIDENCE
    client.submit_ocr_result.return_value = True
    adapter.extract.return_value = OcrResult("SN-0042")
    return client, adapter


@pytest.mark.parametrize("text", ["SN-0042", None], ids=["readable", "unreadable"])
def test_extracts_and_submits_the_claimed_version(worker_dependencies, text):
    client, adapter = worker_dependencies
    result = OcrResult(text)
    adapter.extract.return_value = result
    calls = Mock()
    calls.attach_mock(client, "client")
    calls.attach_mock(adapter, "adapter")

    assert OcrWorker(client, adapter).run_once() is OcrWorkerOutcome.SUBMITTED

    assert calls.mock_calls == [
        call.client.claim_ocr_job(),
        call.client.read_evidence_version(CLAIM),
        call.adapter.extract(EVIDENCE.content, media_type=EVIDENCE.media_type),
        call.client.submit_ocr_result(CLAIM, result),
    ]


def test_rejects_blank_text_as_a_successful_result():
    with pytest.raises(ValueError, match="unreadable"):
        OcrResult(" \n")


def test_no_job_skips_extraction_and_submission(worker_dependencies):
    client, adapter = worker_dependencies
    client.claim_ocr_job.return_value = None

    assert OcrWorker(client, adapter).run_once() is OcrWorkerOutcome.IDLE

    client.read_evidence_version.assert_not_called()
    adapter.extract.assert_not_called()
    client.submit_ocr_result.assert_not_called()


def test_mismatched_evidence_is_never_extracted_or_submitted(worker_dependencies):
    client, adapter = worker_dependencies
    client.read_evidence_version.return_value = replace(EVIDENCE, evidence_version_id="evidence-v3")

    with pytest.raises(ValueError, match="different evidence version"):
        OcrWorker(client, adapter).run_once()

    adapter.extract.assert_not_called()
    client.submit_ocr_result.assert_not_called()


def test_claim_that_expires_before_read_skips_extraction(worker_dependencies):
    client, adapter = worker_dependencies
    client.read_evidence_version.return_value = None

    assert OcrWorker(client, adapter).run_once() is OcrWorkerOutcome.STALE_CLAIM

    adapter.extract.assert_not_called()
    client.submit_ocr_result.assert_not_called()


def test_stale_claim_is_not_submitted_again(worker_dependencies):
    client, adapter = worker_dependencies
    client.submit_ocr_result.return_value = False

    assert OcrWorker(client, adapter).run_once() is OcrWorkerOutcome.STALE_CLAIM

    client.submit_ocr_result.assert_called_once_with(CLAIM, adapter.extract.return_value)


def test_ocr_failure_can_be_reclaimed_under_a_new_job_version(worker_dependencies):
    client, adapter = worker_dependencies
    reclaimed = replace(CLAIM, job_version=5)
    client.claim_ocr_job.side_effect = [CLAIM, reclaimed]
    result = OcrResult("SN-0042")
    adapter.extract.side_effect = [OcrUnavailableError(), result]
    worker = OcrWorker(client, adapter)

    assert worker.run_once() is OcrWorkerOutcome.RETRY_PENDING
    client.submit_ocr_result.assert_not_called()

    assert worker.run_once() is OcrWorkerOutcome.SUBMITTED
    client.submit_ocr_result.assert_called_once_with(reclaimed, result)


@pytest.mark.parametrize("operation", ["claim_ocr_job", "read_evidence_version", "submit_ocr_result"])
def test_task_service_failure_leaves_recovery_to_the_lease(worker_dependencies, operation):
    client, adapter = worker_dependencies
    failing_call = getattr(client, operation)
    failing_call.side_effect = OcrJobClientUnavailableError()

    assert OcrWorker(client, adapter).run_once() is OcrWorkerOutcome.RETRY_PENDING

    failing_call.assert_called_once()
    if operation != "submit_ocr_result":
        adapter.extract.assert_not_called()
        client.submit_ocr_result.assert_not_called()


def test_polling_waits_when_idle_and_honors_stop(worker_dependencies):
    client, adapter = worker_dependencies
    client.claim_ocr_job.side_effect = [CLAIM, None]
    stop = create_autospec(Event, instance=True)
    stop.is_set.side_effect = [False, False, True]

    OcrWorker(client, adapter).run(stop, poll_interval=0.25)

    assert client.claim_ocr_job.call_count == 2
    stop.wait.assert_called_once_with(0.25)
