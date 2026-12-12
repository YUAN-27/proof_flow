import asyncio

import pytest
from pydantic import ValidationError

from proofflow_agent.tools.models import (
    CaseSnapshot,
    CaseStatus,
    EvidenceVersion,
    GetCaseOutput,
    ListEvidenceOutput,
    ReadEvidenceInput,
    ReadEvidenceOutput,
    RequestEvidenceInput,
    RequestEvidenceOutput,
    RunToolInput,
    ToolName,
)
from proofflow_agent.tools.registry import ToolRegistry

EVIDENCE = EvidenceVersion(
    evidence_id="order-1", version=1, evidence_version_id="order-1-v1", filename="order.pdf"
)


class MockTools:
    async def get_case(self, request: RunToolInput) -> GetCaseOutput:
        return GetCaseOutput(
            case=CaseSnapshot(id="case-1", title="Serial dispute", status=CaseStatus.OPEN, version=1),
            evidence_set_version=1,
        )

    async def list_evidence(self, request: RunToolInput) -> ListEvidenceOutput:
        return ListEvidenceOutput(evidence_set_version=1, items=(EVIDENCE,))

    async def read_evidence(self, request: ReadEvidenceInput) -> ReadEvidenceOutput:
        assert (request.evidence_id, request.version) == (EVIDENCE.evidence_id, EVIDENCE.version)
        return ReadEvidenceOutput(evidence=EVIDENCE, text="The order lists SN123.")

    async def request_evidence(self, request: RequestEvidenceInput) -> RequestEvidenceOutput:
        assert str(request.idempotency_key) == "6be7aa31-7fd2-4e78-b604-7d9346bb3943"
        return RequestEvidenceOutput(id="request-1", status="PENDING_REVIEW")


@pytest.mark.parametrize(
    ("name", "arguments", "output_type"),
    [
        (ToolName.GET_CASE, {}, GetCaseOutput),
        (ToolName.LIST_EVIDENCE, {}, ListEvidenceOutput),
        (ToolName.READ_EVIDENCE, {"evidenceId": "order-1", "version": 1}, ReadEvidenceOutput),
        (
            ToolName.REQUEST_EVIDENCE,
            {
                "idempotencyKey": "6be7aa31-7fd2-4e78-b604-7d9346bb3943",
                "gapId": "serial",
                "description": "Clear label photo",
            },
            RequestEvidenceOutput,
        ),
    ],
)
def test_dispatches_typed_requests_and_results(name: ToolName, arguments: dict, output_type: type) -> None:
    registry = ToolRegistry(MockTools())

    result = asyncio.run(registry.invoke(name, {"runId": "run-1", **arguments}))

    assert registry.definition(name).output_model is output_type
    assert isinstance(result, output_type)


def test_registry_rejects_a_read_without_the_exact_version() -> None:
    registry = ToolRegistry(MockTools())

    with pytest.raises(ValidationError):
        asyncio.run(registry.invoke(ToolName.READ_EVIDENCE, {"runId": "run-1", "evidenceId": "order-1"}))
