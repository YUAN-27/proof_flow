"""Planner protocol and a scripted baseline for deterministic replay."""

from collections.abc import Callable
from dataclasses import dataclass
from typing import Protocol

from pydantic import Field, JsonValue

from proofflow_agent.checkpoint.models import ToolStep
from proofflow_agent.schemas.report import AgentModel, Gap, InvestigationReport
from proofflow_agent.tools.models import ToolName


class ToolCall(AgentModel):
    name: ToolName
    arguments: dict[str, JsonValue] = Field(default_factory=dict)


@dataclass(frozen=True, slots=True)
class PlannerContext:
    run_id: str
    steps: tuple[ToolStep, ...]
    remaining_tool_steps: int | None = None


def abstain(run_id: str, reason: str, message: str) -> InvestigationReport:
    return InvestigationReport(
        run_id=run_id, version=1, claims=(), actions=(),
        gaps=(Gap(id=reason, description=message),),
    )


class VerificationFailure(Exception):
    """The planner cannot establish that its inputs belong to this run."""


class Planner(Protocol):
    async def next_action(self, context: PlannerContext) -> ToolCall | InvestigationReport: ...


class BaselinePlanner:
    def __init__(
        self,
        calls: tuple[ToolCall, ...] = (),
        report_builder: Callable[[PlannerContext], InvestigationReport] | None = None,
    ) -> None:
        self._calls = calls
        self._report_builder = report_builder

    async def next_action(self, context: PlannerContext) -> ToolCall | InvestigationReport:
        if len(context.steps) < len(self._calls):
            return self._calls[len(context.steps)]
        if self._report_builder is not None:
            return self._report_builder(context)
        return InvestigationReport(run_id=context.run_id, version=1, claims=(), gaps=(), actions=())
