"""Serializable snapshots of an investigation and the step that changed it."""

from typing import Self

from pydantic import JsonValue, model_validator

from proofflow_agent.schemas.report import AgentModel, InvestigationReport, NonBlankText, PositiveVersion
from proofflow_agent.schemas.report import RunErrorCode, RunStatus
from proofflow_agent.tools.models import ToolErrorCode, ToolName, ToolOutput


class ToolStep(AgentModel):
    name: ToolName
    arguments: dict[str, JsonValue]
    result: ToolOutput | None = None
    error_code: ToolErrorCode | None = None

    @model_validator(mode="after")
    def require_outcome(self) -> Self:
        if (self.result is None) == (self.error_code is None):
            raise ValueError("a tool step must record exactly one result or error code")
        return self


class RunCheckpoint(AgentModel):
    run_id: NonBlankText
    revision: PositiveVersion
    status: RunStatus
    step: ToolStep | None = None
    report: InvestigationReport | None = None
    error_code: RunErrorCode | None = None

    @model_validator(mode="after")
    def check_state(self) -> Self:
        if (self.status == RunStatus.FAILED) != (self.error_code is not None):
            raise ValueError("only failed runs must have an error code")
        if (self.status == RunStatus.SUCCEEDED) != (self.report is not None):
            raise ValueError("only successful runs must have a report")
        if self.report is not None and self.report.run_id != self.run_id:
            raise ValueError("the report must belong to the checkpoint's run")
        return self
