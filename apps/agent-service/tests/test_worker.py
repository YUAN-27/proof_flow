import asyncio
import json
from uuid import uuid4

import httpx
import pytest

from proofflow_agent.runtime.worker import JOBS, work_once


@pytest.mark.parametrize("fault", ["case", "snapshot", "tool", "expired", "lost-response"])
def test_worker_never_publishes_mismatched_inputs_or_retries_an_ambiguous_completion(fault):
    job, run, case = (str(uuid4()) for _ in range(3))
    token = str(uuid4())
    attempts = []

    def handle(request: httpx.Request):
        assert request.headers["Authorization"] == f"Bearer {token}"
        if request.url.path == f"{JOBS}/{job}/progress":
            return httpx.Response(204)
        if request.url.path == f"{JOBS}/claim":
            return httpx.Response(200, json={
                "jobId": job, "jobVersion": 2, "leaseUntil": "2030-01-01T00:00:00Z",
                "runId": run, "caseId": case, "evidenceSetVersion": 0,
            })
        if request.url.path == f"{JOBS}/{job}/complete":
            attempts.append(json.loads(request.content))
            if fault == "lost-response":
                raise httpx.ReadTimeout("no response")
            return httpx.Response(409 if fault == "expired" else 204)
        assert request.headers["X-Job-Id"] == job and request.headers["X-Job-Version"] == "2"
        if request.url.path == f"/internal/v1/investigation-runs/{run}/case":
            if fault == "tool":
                return httpx.Response(503)
            return httpx.Response(200, json={
                "case": {"id": str(uuid4()) if fault == "case" else case,
                         "title": "序列号", "status": "OPEN", "version": 1},
                "evidenceSetVersion": 1 if fault == "snapshot" else 0,
            })
        assert request.url.path == f"/internal/v1/investigation-runs/{run}/evidence"
        return httpx.Response(200, json={"evidenceSetVersion": 0, "items": []})

    async def run_once():
        async with httpx.AsyncClient(base_url="http://test", transport=httpx.MockTransport(handle)) as client:
            return await work_once(client, token)

    if fault == "lost-response":
        with pytest.raises(httpx.ReadTimeout):
            asyncio.run(run_once())
    else:
        assert asyncio.run(run_once()) == (fault != "expired")
    assert len(attempts) == 1
    result = attempts[0]
    assert result["runId"] == run and result["jobVersion"] == 2
    if fault in ("expired", "lost-response"):
        assert result["report"]["runId"] == run and "errorCode" not in result
    else:
        assert result["errorCode"] == ("TOOL_ERROR" if fault == "tool" else "VERIFICATION_FAILED")
        assert "report" not in result
