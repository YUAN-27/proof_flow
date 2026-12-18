"""Minimal investigation runner with typed tools, checkpoints, and an optional verifier."""

from collections.abc import Awaitable, Callable
from dataclasses import dataclass

from pydantic import ValidationError

from proofflow_agent.checkpoint.models import RunCheckpoint, ToolStep
from proofflow_agent.checkpoint.store import CheckpointConflict, CheckpointStore
from proofflow_agent.planner.baseline import Planner, PlannerContext, ToolCall, VerificationFailure
from proofflow_agent.schemas.report import EvidenceReference, InvestigationReport, RunErrorCode, RunStatus
from proofflow_agent.tools.models import ReadEvidenceOutput, ToolError, ToolErrorCode, ToolName
from proofflow_agent.tools.registry import ToolRegistry
from proofflow_agent.verifier.citations import EvidenceVerifier, UnverifiedCitation


@dataclass(frozen=True, slots=True)
class RunResult:
    checkpoint: RunCheckpoint
    unverified_citations: tuple[UnverifiedCitation, ...] = ()


class InvestigationRuntime:
    def __init__(
        self,
        planner: Planner,
        tools: ToolRegistry,
        checkpoints: CheckpointStore,
        *,
        verifier: EvidenceVerifier | None = None,
        max_tool_steps: int = 8,
        on_checkpoint: Callable[[tuple[ToolStep, ...]], Awaitable[None]] | None = None,
    ) -> None:
        if max_tool_steps < 0:
            raise ValueError("max_tool_steps must be nonnegative")
        self._planner = planner
        self._tools = tools
        self._checkpoints = checkpoints
        self._verifier = verifier
        self._max_tool_steps = max_tool_steps
        self._on_checkpoint = on_checkpoint

    async def run(self, run_id: str, *, resume: bool = False) -> RunResult:
        """Replay the deterministic read plan against saved results, then continue live."""
        history = self._checkpoints.history(run_id)
        if history and not resume:
            raise CheckpointConflict("A checkpoint already exists for this run")
        for index, saved in enumerate(history, start=1):
            if saved.run_id != run_id or saved.revision != index:
                raise CheckpointConflict("Invalid run or revision sequence")
            if index >= 3 and saved.status != RunStatus.RUNNING and index != len(history):
                raise CheckpointConflict("History continues past a terminal checkpoint")
            if index >= 3 and saved.status == RunStatus.RUNNING and saved.step is None:
                raise CheckpointConflict("Missing tool result")
        # Both stores enforce equality when re-saving an existing revision.
        self._checkpoints.save(RunCheckpoint(run_id=run_id, revision=1, status=RunStatus.QUEUED))
        self._checkpoints.save(RunCheckpoint(run_id=run_id, revision=2, status=RunStatus.RUNNING))
        steps: list[ToolStep] = []
        read_versions: set[EvidenceReference] = set()

        while True:
            revision = len(steps) + 3
            if (
                revision == len(history)
                and history[revision - 1].status == RunStatus.FAILED
                and history[revision - 1].step is None
            ):
                return RunResult(history[revision - 1])
            context = PlannerContext(
                run_id, tuple(step.model_copy(deep=True) for step in steps),
                remaining_tool_steps=self._max_tool_steps - len(steps),
            )
            try:
                action = await self._planner.next_action(context)
            except VerificationFailure:
                return self._failed(run_id, revision, RunErrorCode.VERIFICATION_FAILED)
            except Exception:
                return self._failed(run_id, revision, RunErrorCode.INTERNAL_ERROR)
            if isinstance(action, InvestigationReport):
                return self._publish(run_id, revision, action, frozenset(read_versions))
            if len(steps) == self._max_tool_steps:
                return self._failed(run_id, revision, RunErrorCode.INTERNAL_ERROR)

            if resume and action.name == ToolName.REQUEST_EVIDENCE:
                raise CheckpointConflict("Recovery only supports read-only investigations")
            if revision <= len(history):
                step = history[revision - 1].step
                if (step is None or step.name != action.name
                        or step.arguments != {**action.arguments, "runId": run_id}):
                    raise CheckpointConflict("Saved step differs from the current plan")
            else:
                step = await self._run_tool(run_id, action)
            if step.error_code is not None:
                return self._failed(run_id, revision, RunErrorCode.TOOL_ERROR, step=step)
            if step.name == ToolName.READ_EVIDENCE and isinstance(step.result, ReadEvidenceOutput):
                evidence = step.result.evidence
                read_versions.add(EvidenceReference(evidence_id=evidence.evidence_id, version=evidence.version))
            steps.append(step)
            self._checkpoints.save(
                RunCheckpoint(run_id=run_id, revision=revision, status=RunStatus.RUNNING, step=step)
            )
            # A reclaimed lease only needs the latest replayed prefix, not every earlier revision.
            if self._on_checkpoint is not None and revision >= len(history):
                await self._on_checkpoint(tuple(steps))

    async def _run_tool(self, run_id: str, call: ToolCall) -> ToolStep:
        arguments = {**call.arguments, "runId": run_id}
        try:
            result = await self._tools.invoke(call.name, arguments)
        except ToolError as error:
            return ToolStep(name=call.name, arguments=arguments, error_code=error.code)
        except ValidationError:
            return ToolStep(name=call.name, arguments=arguments, error_code=ToolErrorCode.INVALID_REQUEST)
        return ToolStep(name=call.name, arguments=arguments, result=result)

    def _publish(
        self,
        run_id: str,
        revision: int,
        report: InvestigationReport,
        read_versions: frozenset[EvidenceReference],
    ) -> RunResult:
        if report.run_id != run_id:
            return self._failed(run_id, revision, RunErrorCode.INTERNAL_ERROR)
        if self._verifier is not None:
            issues = self._verifier.verify(report, read_versions)
            if issues:
                failure = self._failed(run_id, revision, RunErrorCode.VERIFICATION_FAILED)
                return RunResult(failure.checkpoint, unverified_citations=issues)
        checkpoint = RunCheckpoint(
            run_id=run_id, revision=revision, status=RunStatus.SUCCEEDED, report=report
        )
        self._checkpoints.save(checkpoint)
        return RunResult(checkpoint)

    def _failed(
        self, run_id: str, revision: int, error: RunErrorCode, *, step: ToolStep | None = None
    ) -> RunResult:
        checkpoint = RunCheckpoint(
            run_id=run_id, revision=revision, status=RunStatus.FAILED, error_code=error, step=step
        )
        self._checkpoints.save(checkpoint)
        return RunResult(checkpoint)
