import asyncio
import json
from collections.abc import Awaitable, Callable
from uuid import UUID

import httpx
import pytest

from proofflow_agent.adapters.java_http import JavaHttpTools
from proofflow_agent.tools.models import (
    ReadEvidenceInput,
    RequestEvidenceInput,
    RunToolInput,
    ToolError,
    ToolErrorCode,
)


RUN = "7f3659dd-2b81-4411-8337-a738a7462c32"
CASE = "cb9d71c5-81da-41c5-905b-b8b868e6be65"
EVIDENCE_ID = "9dfa69de-459d-4170-a452-6ee0948403f1"
KEY = "6be7aa31-7fd2-4e78-b604-7d9346bb3943"
BASE = f"/internal/v1/investigation-runs/{RUN}"
EVIDENCE = {
    "evidenceId": EVIDENCE_ID,
    "version": 2,
    "evidenceVersionId": "3665bd39-be71-4426-ac29-38cc0170c76e",
    "filename": "order.pdf",
}


def run_tool[ResultT](
    transport: Callable[[httpx.Request], httpx.Response],
    action: Callable[[JavaHttpTools], Awaitable[ResultT]],
) -> ResultT:
    async def run() -> ResultT:
        async with httpx.AsyncClient(
            base_url="http://business-api", transport=httpx.MockTransport(transport)
        ) as client:
            return await action(JavaHttpTools(client, service_token="test-token"))

    return asyncio.run(run())


def test_read_tools_use_the_run_path_and_parse_camel_case_payloads() -> None:
    responses = {
        f"{BASE}/case": {
            "case": {"id": CASE, "title": "Serial dispute", "status": "OPEN", "version": 2},
            "evidenceSetVersion": 3,
        },
        f"{BASE}/evidence": {"items": [EVIDENCE], "evidenceSetVersion": 3},
        f"{BASE}/evidence/{EVIDENCE_ID}/versions/2": {"evidence": EVIDENCE, "text": "SN123"},
    }

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.method == "GET"
        assert request.headers["Authorization"] == "Bearer test-token"
        return httpx.Response(200, json=responses[request.url.path])

    async def exercise(tools: JavaHttpTools) -> None:
        case = await tools.get_case(RunToolInput(run_id=RUN))
        listed = await tools.list_evidence(RunToolInput(run_id=RUN))
        read = await tools.read_evidence(
            ReadEvidenceInput(run_id=RUN, evidence_id=EVIDENCE_ID, version=2)
        )
        assert case.case.id == CASE
        assert case.evidence_set_version == listed.evidence_set_version == 3
        assert listed.items == (read.evidence,)
        assert read.text == "SN123"

    run_tool(handler, exercise)


@pytest.mark.parametrize("status", [200, 201])
def test_request_evidence_uses_the_idempotency_header(status: int) -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == f"{BASE}/evidence-requests"
        assert request.method == "POST"
        assert request.headers["Idempotency-Key"] == KEY
        assert json.loads(request.content) == {"gapId": "serial", "description": "Clear label photo"}
        return httpx.Response(status, json={"id": KEY, "status": "PENDING_REVIEW"})

    request = RequestEvidenceInput(
        run_id=RUN, idempotency_key=UUID(KEY), gap_id="serial", description="Clear label photo"
    )
    receipt = run_tool(handler, lambda tools: tools.request_evidence(request))
    assert receipt.id == KEY


@pytest.mark.parametrize(
    ("response", "code"),
    [
        (httpx.Response(401), ToolErrorCode.UNAUTHENTICATED),
        (httpx.Response(403), ToolErrorCode.TOOL_FORBIDDEN),
        (
            httpx.Response(404, json={"code": "EVIDENCE_VERSION_NOT_FOUND"}),
            ToolErrorCode.EVIDENCE_VERSION_NOT_FOUND,
        ),
        (httpx.Response(503), ToolErrorCode.TOOL_UNAVAILABLE),
        (httpx.Response(200, json={"evidence": EVIDENCE}), ToolErrorCode.TOOL_UNAVAILABLE),
        (
            httpx.Response(200, json={"evidence": {**EVIDENCE, "version": 1}, "text": "old"}),
            ToolErrorCode.TOOL_UNAVAILABLE,
        ),
    ],
)
def test_handles_tool_failures(response: httpx.Response, code: ToolErrorCode) -> None:
    request = ReadEvidenceInput(run_id=RUN, evidence_id=EVIDENCE_ID, version=2)
    with pytest.raises(ToolError) as error:
        run_tool(lambda _: response, lambda tools: tools.read_evidence(request))
    assert error.value.code == code


def test_timeout_maps_to_tool_unavailable() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("Test timeout", request=request)

    with pytest.raises(ToolError) as error:
        run_tool(handler, lambda tools: tools.get_case(RunToolInput(run_id=RUN)))
    assert error.value.code == ToolErrorCode.TOOL_UNAVAILABLE


def test_invalid_run_id_is_rejected_before_a_request() -> None:
    def handler(_: httpx.Request) -> httpx.Response:
        pytest.fail("Invalid run ID must be rejected before sending a request")

    with pytest.raises(ToolError) as error:
        run_tool(handler, lambda tools: tools.get_case(RunToolInput(run_id="../fixture")))
    assert error.value.code == ToolErrorCode.INVALID_REQUEST
