"""Models for evidence citations and structured investigation reports."""

from enum import StrEnum
from typing import Annotated, Literal, Self

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, field_validator, model_validator
from pydantic.alias_generators import to_camel


type NonBlankText = Annotated[str, StringConstraints(strict=True, pattern=r"\S")]
type PositiveVersion = Annotated[int, Field(strict=True, ge=1, le=2**63 - 1)]
type EvidenceSetVersion = Annotated[int, Field(strict=True, ge=0, le=2**63 - 1)]


class AgentModel(BaseModel):
    model_config = ConfigDict(
        alias_generator=to_camel,
        validate_by_name=True,
        extra="forbid",
    )


class RunStatus(StrEnum):
    QUEUED = "QUEUED"
    RUNNING = "RUNNING"
    SUCCEEDED = "SUCCEEDED"
    FAILED = "FAILED"


class RunErrorCode(StrEnum):
    TOOL_ERROR = "TOOL_ERROR"
    VERIFICATION_FAILED = "VERIFICATION_FAILED"
    INTERNAL_ERROR = "INTERNAL_ERROR"


class EvidenceReference(AgentModel):
    model_config = ConfigDict(frozen=True)

    evidence_id: NonBlankText
    version: PositiveVersion


class Claim(AgentModel):
    text: NonBlankText
    citations: Annotated[tuple[EvidenceReference, ...], Field(min_length=1)]

    @field_validator("citations")
    @classmethod
    def require_distinct_citations(
        cls, citations: tuple[EvidenceReference, ...]
    ) -> tuple[EvidenceReference, ...]:
        if len(set(citations)) != len(citations):
            raise ValueError("citations must be distinct")
        return citations


class Gap(AgentModel):
    id: NonBlankText
    description: NonBlankText


class RequestEvidenceAction(AgentModel):
    type: Literal["request_evidence"] = "request_evidence"
    gap_id: NonBlankText
    description: NonBlankText


class InvestigationReport(AgentModel):
    run_id: NonBlankText
    version: PositiveVersion
    claims: tuple[Claim, ...]
    gaps: tuple[Gap, ...]
    actions: tuple[RequestEvidenceAction, ...]

    @model_validator(mode="after")
    def check_gap_references(self) -> Self:
        gap_ids = {gap.id for gap in self.gaps}
        if len(gap_ids) != len(self.gaps):
            raise ValueError("gap IDs must be unique within the report")
        if any(action.gap_id not in gap_ids for action in self.actions):
            raise ValueError("each action must refer to a gap in the report")
        return self
