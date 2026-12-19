"""Run-scoped offline tools backed by a validated CaseGym fixture."""

import json
from pathlib import Path
from typing import Literal, Self
from uuid import NAMESPACE_URL, UUID, uuid5

from jsonschema import Draft202012Validator
from pydantic import Field, model_validator

from proofflow_agent.schemas.report import AgentModel, EvidenceReference, NonBlankText, PositiveVersion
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
    ToolError,
    ToolErrorCode,
    ToolName,
)


class FixtureEvidence(AgentModel):
    id: NonBlankText
    version: PositiveVersion
    text: NonBlankText
    filename: NonBlankText | None = None


class CaseGymCase(AgentModel):
    case_id: NonBlankText
    title: NonBlankText | None = None
    template_family: NonBlankText
    split: Literal["dev", "test"]
    dispute_type: NonBlankText
    evidence_versions: tuple[FixtureEvidence, ...]
    timeline_events: tuple[dict[str, object], ...]
    expected_claims: tuple[NonBlankText, ...]
    expected_sources: dict[str, tuple[EvidenceReference, ...]] = Field(default_factory=dict)
    forbidden_claims: tuple[NonBlankText, ...]
    expected_gaps: tuple[NonBlankText, ...]
    allowed_actions: tuple[ToolName, ...]
    fault_schedule: tuple[dict[str, object], ...]
    rubric: tuple[NonBlankText, ...]

    @model_validator(mode="after")
    def require_unique_evidence_versions(self) -> Self:
        versions = {(item.id, item.version) for item in self.evidence_versions}
        if len(versions) != len(self.evidence_versions):
            raise ValueError("duplicate evidence ID and version")
        latest = {}
        for item in self.evidence_versions:
            latest[item.id] = max(latest.get(item.id, 0), item.version)
        for claim, sources in self.expected_sources.items():
            if claim not in self.expected_claims or not sources or len(set(sources)) != len(sources):
                raise ValueError("expected sources require a known claim and distinct references")
            if any(latest.get(ref.evidence_id) != ref.version for ref in sources):
                raise ValueError("expected source outside the selected snapshot")
        return self


def load_case(path: Path, *, schema_path: Path | None = None) -> CaseGymCase:
    if schema_path is None:
        schema_path = path.parent.parent / "case.schema.json"
    schema = json.loads(schema_path.read_text(encoding="utf-8"))
    payload = json.loads(path.read_text(encoding="utf-8"))
    Draft202012Validator.check_schema(schema)
    Draft202012Validator(schema).validate(payload)
    return CaseGymCase.model_validate(payload)


class CaseGymTools:
    def __init__(self, case: CaseGymCase, *, run_id: str) -> None:
        self._run_id = run_id
        self._case = CaseSnapshot(
            id=case.case_id, title=case.title or case.case_id, status=CaseStatus.OPEN, version=1
        )
        self._allowed_actions = frozenset(case.allowed_actions)
        self._evidence: dict[str, FixtureEvidence] = {}
        for item in case.evidence_versions:
            previous = self._evidence.get(item.id)
            if previous is None or item.version > previous.version:
                self._evidence[item.id] = item
        self._evidence_set_version = int(bool(self._evidence))
        self._requests: dict[UUID, tuple[RequestEvidenceInput, RequestEvidenceOutput]] = {}

    def _authorize(self, request: RunToolInput, tool: ToolName) -> None:
        if request.run_id != self._run_id:
            raise ToolError(ToolErrorCode.RUN_NOT_FOUND, "CaseGym run not found")
        if tool not in self._allowed_actions:
            raise ToolError(ToolErrorCode.TOOL_FORBIDDEN, f"Fixture does not allow {tool}")

    def _metadata(self, item: FixtureEvidence) -> EvidenceVersion:
        identity = json.dumps([self._case.id, item.id, item.version])
        return EvidenceVersion(
            evidence_id=item.id,
            version=item.version,
            evidence_version_id=str(uuid5(NAMESPACE_URL, identity)),
            filename=item.filename or f"{item.id}.txt",
        )

    async def get_case(self, request: RunToolInput) -> GetCaseOutput:
        self._authorize(request, ToolName.GET_CASE)
        return GetCaseOutput(case=self._case.model_copy(), evidence_set_version=self._evidence_set_version)

    async def list_evidence(self, request: RunToolInput) -> ListEvidenceOutput:
        self._authorize(request, ToolName.LIST_EVIDENCE)
        return ListEvidenceOutput(
            evidence_set_version=self._evidence_set_version,
            items=tuple(self._metadata(item) for item in self._evidence.values()),
        )

    async def read_evidence(self, request: ReadEvidenceInput) -> ReadEvidenceOutput:
        self._authorize(request, ToolName.READ_EVIDENCE)
        item = self._evidence.get(request.evidence_id)
        if item is None or item.version != request.version:
            raise ToolError(ToolErrorCode.EVIDENCE_VERSION_NOT_FOUND, "Version outside the fixture snapshot")
        return ReadEvidenceOutput(evidence=self._metadata(item), text=item.text)

    async def request_evidence(self, request: RequestEvidenceInput) -> RequestEvidenceOutput:
        self._authorize(request, ToolName.REQUEST_EVIDENCE)
        previous = self._requests.get(request.idempotency_key)
        if previous is not None:
            original, receipt = previous
            if original != request:
                raise ToolError(ToolErrorCode.IDEMPOTENCY_CONFLICT, "Key already used for another request")
            return receipt.model_copy()
        identity = json.dumps([self._run_id, str(request.idempotency_key)])
        receipt = RequestEvidenceOutput(id=str(uuid5(NAMESPACE_URL, identity)), status="PENDING_REVIEW")
        self._requests[request.idempotency_key] = (request.model_copy(), receipt)
        return receipt.model_copy()
