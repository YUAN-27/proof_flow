"""Typed requests and results common to the HTTP and offline tool adapters."""

from enum import StrEnum
from typing import Literal
from uuid import UUID

from proofflow_agent.schemas.report import (
    AgentModel,
    EvidenceReference,
    EvidenceSetVersion,
    NonBlankText,
    PositiveVersion,
)


class CaseStatus(StrEnum):
    OPEN = "OPEN"
    IN_REVIEW = "IN_REVIEW"
    CLOSED = "CLOSED"


class ToolName(StrEnum):
    GET_CASE = "get_case"
    LIST_EVIDENCE = "list_evidence"
    READ_EVIDENCE = "read_evidence"
    REQUEST_EVIDENCE = "request_evidence"


class ToolErrorCode(StrEnum):
    INVALID_REQUEST = "INVALID_REQUEST"
    UNAUTHENTICATED = "UNAUTHENTICATED"
    TOOL_FORBIDDEN = "TOOL_FORBIDDEN"
    RUN_NOT_FOUND = "RUN_NOT_FOUND"
    EVIDENCE_VERSION_NOT_FOUND = "EVIDENCE_VERSION_NOT_FOUND"
    IDEMPOTENCY_CONFLICT = "IDEMPOTENCY_CONFLICT"
    RUN_NOT_WRITABLE = "RUN_NOT_WRITABLE"
    TOOL_UNAVAILABLE = "TOOL_UNAVAILABLE"


class ToolError(Exception):
    def __init__(self, code: ToolErrorCode, detail: str) -> None:
        super().__init__(detail)
        self.code = code


class RunToolInput(AgentModel):
    run_id: NonBlankText


class ReadEvidenceInput(RunToolInput, EvidenceReference):
    pass


class RequestEvidenceInput(RunToolInput):
    idempotency_key: UUID
    gap_id: NonBlankText
    description: NonBlankText


class CaseSnapshot(AgentModel):
    id: NonBlankText
    title: NonBlankText
    status: CaseStatus
    version: PositiveVersion
    description: str | None = None


class GetCaseOutput(AgentModel):
    case: CaseSnapshot
    evidence_set_version: EvidenceSetVersion


class EvidenceVersion(EvidenceReference):
    evidence_version_id: NonBlankText
    filename: NonBlankText


class ListEvidenceOutput(AgentModel):
    evidence_set_version: EvidenceSetVersion
    items: tuple[EvidenceVersion, ...]


class ReadEvidenceOutput(AgentModel):
    evidence: EvidenceVersion
    text: NonBlankText


class RequestEvidenceOutput(AgentModel):
    id: NonBlankText
    status: Literal["PENDING_REVIEW"]


type ToolOutput = GetCaseOutput | ListEvidenceOutput | ReadEvidenceOutput | RequestEvidenceOutput
