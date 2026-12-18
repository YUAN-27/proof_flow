import asyncio
import json
from uuid import uuid4

import httpx
import pytest

from proofflow_agent.adapters.deepseek import DeepSeekMessages
from proofflow_agent.runtime.worker import JOBS, work_once


class JavaFixture:
    def __init__(self):
        self.job = str(uuid4())
        self.run = str(uuid4())
        self.case = str(uuid4())
        self.version = 1
        self.items = [
            {"evidenceId": str(uuid4()), "version": 1, "evidenceVersionId": str(uuid4()), "filename": name}
            for name in ("order.pdf", "device.png")
        ]
        self.calls = []
        self.results = []
        self.renewals = []
        self.progress = []

    async def handle(self, request):
        path = request.url.path
        if path == f"{JOBS}/{self.job}/progress":
            self.progress.append(json.loads(request.content))
            return httpx.Response(204)
        self.calls.append(path)
        if path == f"{JOBS}/claim":
            self.version += 1
            return httpx.Response(200, json={
                "runId": self.run, "caseId": self.case, "jobId": self.job, "jobVersion": self.version,
                "leaseUntil": "2030-01-01T00:00:00Z", "evidenceSetVersion": 2,
            })
        if path == f"{JOBS}/{self.job}/renew":
            self.renewals.append(json.loads(request.content))
            return httpx.Response(204)
        if path == f"{JOBS}/{self.job}/complete":
            self.results.append(json.loads(request.content))
            return httpx.Response(204)
        assert request.headers["X-Job-Version"] == str(self.version)
        assert request.headers["X-Job-Id"] == self.job
        if path.endswith("/case"):
            return httpx.Response(200, json={
                "case": {"id": self.case, "title": "序列号", "status": "OPEN", "version": 1},
                "evidenceSetVersion": 2,
            })
        if path.endswith("/evidence"):
            return httpx.Response(200, json={"items": self.items, "evidenceSetVersion": 2})
        for item, text in zip(self.items, ("订单序列号为 SN123。", "实收设备序列号为 SN987。")):
            if path.endswith(f"/{item['evidenceId']}/versions/1"):
                return httpx.Response(200, json={"evidence": item, "text": text})
        raise AssertionError(path)


async def attempt(handle, directory, interval=40, *, provider=None):
    async with httpx.AsyncClient(base_url="http://test", transport=httpx.MockTransport(handle)) as client:
        return await asyncio.wait_for(
            work_once(client, str(uuid4()), checkpoint_dir=directory, heartbeat_interval=interval, provider=provider), timeout=5,
        )


def test_llm_recovery_replays_logged_choices_without_rebilling_or_leaking_java_headers(tmp_path):
    java = JavaFixture()
    requests = []

    def messages(request):
        assert request.url.host == "api.deepseek.com"
        assert "X-Job-Id" not in request.headers
        data = json.loads(json.loads(request.content)["messages"][0]["content"])
        requests.append(data)
        if data["pending"]:
            name = "read_evidence"
            arguments = {"index": len(data["pending"]) - 1}
        else:
            name = "submit_findings"
            arguments = {"facts": [{"source": 0, "kind": "device", "value": "SN987"}]}
        return httpx.Response(200, json={
            "stop_reason": "tool_use", "content": [{"type": "tool_use", "name": name, "input": arguments}],
        })

    async def interrupted(request):
        if java.items[0]["evidenceId"] in request.url.path:
            raise asyncio.CancelledError
        return await java.handle(request)

    async def lost_response(request):
        response = await java.handle(request)
        if request.url.path.endswith("/complete"):
            raise httpx.ReadTimeout("no reply")
        return response

    async def launch(handle):
        async with httpx.AsyncClient(transport=httpx.MockTransport(messages)) as inference:
            provider = DeepSeekMessages(inference, token=str(uuid4()), model="test")
            return await attempt(handle, tmp_path, provider=provider)

    with pytest.raises(asyncio.CancelledError):
        asyncio.run(launch(interrupted))
    assert len(requests) == 2
    assert requests[1]["sentences"][0]["text"] == "实收设备序列号为 SN987"
    with pytest.raises(httpx.ReadTimeout):
        asyncio.run(launch(lost_response))
    assert len(requests) == 3
    assert asyncio.run(launch(java.handle))
    assert len(requests) == 3
    assert java.results[0]["report"] == java.results[1]["report"]
    assert java.results[0]["report"]["trace"] == {
        "planner": "MODEL", "caseVersion": 1, "evidenceSetVersion": 2, "evidenceCount": 2,
        "reads": [{"evidenceId": item["evidenceId"], "version": 1} for item in reversed(java.items)],
    }
    assert java.results[-1]["jobVersion"] == 4
    assert not list(tmp_path.rglob("*.json"))


def test_model_failure_reports_internal_error_without_publishing_a_rule_result(tmp_path):
    java = JavaFixture()

    async def launch():
        async with httpx.AsyncClient(transport=httpx.MockTransport(lambda _: httpx.Response(503))) as client:
            provider = DeepSeekMessages(client, token=str(uuid4()), model="test")
            return await attempt(java.handle, tmp_path, provider=provider)

    assert asyncio.run(launch())
    assert java.results[0]["errorCode"] == "INTERNAL_ERROR"
    assert "report" not in java.results[0]


def test_reclaim_after_lost_failure_completion_preserves_original_error_code(tmp_path):
    java = JavaFixture()
    calls = 0

    def inference_handle(_request):
        nonlocal calls
        calls += 1
        if calls == 1:
            return httpx.Response(503)
        return httpx.Response(200, json={
            "stop_reason": "tool_use",
            "content": [{"type": "tool_use", "name": "read_evidence", "input": {"index": 0}}],
        })

    async def lost_response(request):
        response = await java.handle(request)
        if request.url.path.endswith("/complete"):
            raise httpx.ReadTimeout("no reply")
        return response

    async def launch(handle):
        async with httpx.AsyncClient(transport=httpx.MockTransport(inference_handle)) as client:
            provider = DeepSeekMessages(client, token=str(uuid4()), model="test")
            return await attempt(handle, tmp_path, provider=provider)

    with pytest.raises(httpx.ReadTimeout):
        asyncio.run(launch(lost_response))
    assert calls == 1
    assert java.results[0]["errorCode"] == "INTERNAL_ERROR"
    assert asyncio.run(launch(java.handle))
    assert calls == 1
    assert java.results[1]["errorCode"] == "INTERNAL_ERROR"
    assert "report" not in java.results[1]
    assert not list(tmp_path.rglob("*.json"))


@pytest.mark.parametrize("status", [409, 503])
def test_progress_is_optional_but_lease_loss_stops_execution(tmp_path, status):
    java = JavaFixture()

    async def handle(request):
        if request.url.path.endswith("/progress"):
            return httpx.Response(status)
        return await java.handle(request)

    assert asyncio.run(attempt(handle, tmp_path)) == (status == 503)
    if status == 409:
        assert not java.results
        assert not any("/versions/" in path for path in java.calls)
    else:
        assert len(java.results[0]["report"]["trace"]["reads"]) == 2


def test_reclaim_reuses_the_read_prefix_and_revalidates_citations(tmp_path):
    java = JavaFixture()

    async def interrupt(request):
        if java.items[1]["evidenceId"] in request.url.path:
            raise asyncio.CancelledError
        return await java.handle(request)

    with pytest.raises(asyncio.CancelledError):
        asyncio.run(attempt(interrupt, tmp_path))
    assert not java.results
    assert len(list(tmp_path.rglob("*.json"))) == 1
    java.calls.clear()
    assert asyncio.run(attempt(java.handle, tmp_path))
    assert not list(tmp_path.rglob("*.json"))
    assert len(java.calls) == 3  # claim, second read, complete
    assert java.items[1]["evidenceId"] in java.calls[1]
    result, = java.results
    assert result["jobVersion"] == 3
    assert [(entry["jobVersion"], len(entry["trace"]["reads"])) for entry in java.progress] == [
        (2, 0), (2, 1), (3, 1), (3, 2),
    ]
    assert java.progress[-1] == {"jobVersion": 3, "runId": java.run, "trace": result["report"]["trace"]}
    comparison = result["report"]["claims"][-1]
    assert comparison["text"] == "订单与实收设备序列号不一致"
    assert [ref["evidenceId"] for ref in comparison["citations"]] == [x["evidenceId"] for x in java.items]


def test_reclaim_after_lost_completion_response_rebuilds_the_same_report(tmp_path):
    java = JavaFixture()

    async def lose_response(request):
        response = await java.handle(request)
        if request.url.path.endswith("/complete"):
            raise httpx.ReadTimeout("lost response")
        return response

    with pytest.raises(httpx.ReadTimeout):
        asyncio.run(attempt(lose_response, tmp_path))
    assert len(java.results) == 1
    java.calls.clear()
    assert asyncio.run(attempt(java.handle, tmp_path))
    assert java.calls == [f"{JOBS}/claim", f"{JOBS}/{java.job}/complete"]
    assert java.results[1]["report"] == java.results[0]["report"]
    assert java.results[1]["jobVersion"] > java.results[0]["jobVersion"]


@pytest.mark.parametrize("lost", [True, False])
def test_heartbeat_keeps_a_blocked_read_alive_or_cancels_it_on_lease_loss(tmp_path, lost):
    java = JavaFixture()
    renewed = asyncio.Event()
    stopped = asyncio.Event()

    async def handle(request):
        if request.url.path.endswith("/case"):
            try:
                await renewed.wait()
            finally:
                stopped.set()
        response = await java.handle(request)
        if request.url.path.endswith("/renew"):
            if lost:
                return httpx.Response(409)
            renewed.set()
        return response

    assert asyncio.run(attempt(handle, tmp_path, interval=0.01)) is not lost
    assert stopped.is_set()
    assert java.renewals[0] == {"runId": java.run, "jobVersion": 2}
    assert len(java.results) == int(not lost)


@pytest.mark.parametrize("status, expected", [(409, 0), (403, 1), (503, 3)])
def test_lease_conflicts_never_complete_and_retries_are_bounded(tmp_path, status, expected):
    java = JavaFixture()
    calls = []

    async def handle(request):
        if request.url.path.endswith("/case"):
            calls.append(request)
            return httpx.Response(status)
        return await java.handle(request)

    asyncio.run(attempt(handle, tmp_path))
    assert len(calls) == max(1, expected)
    if status == 409:
        assert not java.results
    else:
        assert java.results[0]["errorCode"] == "TOOL_ERROR"


def test_corrupted_step_arguments_do_not_trigger_a_different_read_or_publish(tmp_path):
    java = JavaFixture()

    async def interrupt(request):
        if request.url.path.endswith("/evidence"):
            raise asyncio.CancelledError
        return await java.handle(request)

    with pytest.raises(asyncio.CancelledError):
        asyncio.run(attempt(interrupt, tmp_path))
    path, = tmp_path.rglob("*.json")
    history = json.loads(path.read_text(encoding="utf-8"))
    history[-1]["step"]["arguments"]["runId"] = str(uuid4())
    path.write_text(json.dumps(history), encoding="utf-8")
    java.calls.clear()
    assert asyncio.run(attempt(java.handle, tmp_path))
    assert java.calls == [f"{JOBS}/claim", f"{JOBS}/{java.job}/complete"]
    assert java.results[0]["errorCode"] == "VERIFICATION_FAILED"
    assert "report" not in java.results[0]


def test_failed_heartbeat_abandons_attempt_without_submitting(tmp_path):
    java = JavaFixture()
    pulses = []

    async def handle(request):
        if request.url.path.endswith("/case"):
            await asyncio.Event().wait()
        if request.url.path.endswith("/renew"):
            pulses.append(request)
            return httpx.Response(503)
        return await java.handle(request)

    with pytest.raises(httpx.HTTPStatusError):
        asyncio.run(attempt(handle, tmp_path, interval=0.01))
    assert len(pulses) == 3 and not java.results
    assert list(tmp_path.rglob("*.json"))


def test_transient_read_errors_retry_only_the_current_request(tmp_path):
    java = JavaFixture()
    reads = []

    async def handle(request):
        if request.url.path.endswith("/evidence"):
            reads.append(request)
            if len(reads) == 1:
                raise httpx.ReadTimeout("interrupted")
            if len(reads) == 2:
                return httpx.Response(503)
        return await java.handle(request)

    assert asyncio.run(attempt(handle, tmp_path))
    assert len(reads) == 3
    assert len(java.results) == 1 and "report" in java.results[0]
    assert sum(path.endswith("/case") for path in java.calls) == 1
