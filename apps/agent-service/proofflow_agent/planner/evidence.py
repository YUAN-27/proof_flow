"""Plan a read-only investigation against the evidence snapshot pinned to a run."""

from collections.abc import Callable
from dataclasses import dataclass

from proofflow_agent.context.builder import ContextBuilder
from proofflow_agent.planner.baseline import PlannerContext, ToolCall, VerificationFailure, abstain
from proofflow_agent.planner.model import ModelPolicy
from proofflow_agent.schemas.report import InvestigationReport
from proofflow_agent.skills.after_sales import build_report, next_attachment, relevant_statements
from proofflow_agent.tools.models import GetCaseOutput, ListEvidenceOutput, ReadEvidenceOutput, ToolName


@dataclass(frozen=True, slots=True)
class PlanningStep:
    remaining: int
    gap_ids: tuple[str, ...]
    next_evidence_id: str | None


class EvidencePlanner:
    def __init__(
        self, *, case_id: str | None = None, snapshot: int | None = None,
        builder: ContextBuilder | None = None,
        policy: ModelPolicy | None = None,
        observe: Callable[[PlanningStep], None] | None = None,
    ) -> None:
        self._policy = policy
        self._observe = observe
        self._builder = builder or ContextBuilder()
        self._case_id = case_id
        self._snapshot = snapshot

    async def next_action(self, context: PlannerContext) -> ToolCall | InvestigationReport:
        steps = context.steps
        if len(steps) < 2 and context.remaining_tool_steps == 0:
            return abstain(context.run_id, "incomplete-snapshot", "工具预算不足，无法核对工单和证据清单。")
        if not steps:
            return ToolCall(name=ToolName.GET_CASE)
        first = steps[0].result
        if steps[0].name != ToolName.GET_CASE or not isinstance(first, GetCaseOutput):
            raise VerificationFailure("Expected the leased case")
        if self._case_id is not None and first.case.id != self._case_id:
            raise VerificationFailure("Case does not match the lease")
        if self._snapshot is not None and first.evidence_set_version != self._snapshot:
            raise VerificationFailure("Snapshot does not match the lease")
        if len(steps) == 1:
            return ToolCall(name=ToolName.LIST_EVIDENCE)

        case, listing = first, steps[1].result
        if steps[1].name != ToolName.LIST_EVIDENCE or not isinstance(listing, ListEvidenceOutput):
            raise VerificationFailure("Missing case or evidence listing")
        if case.evidence_set_version != listing.evidence_set_version:
            raise VerificationFailure("Evidence set changed during the investigation")
        items = listing.items
        if not listing.evidence_set_version and items:
            raise VerificationFailure("The empty snapshot cannot have attachments")
        if len({item.evidence_id for item in items}) != len(items):
            raise VerificationFailure("Multiple revisions for one attachment in a snapshot")
        if len({item.evidence_version_id for item in items}) != len(items):
            raise VerificationFailure("An extraction revision belongs to multiple attachments")

        # A matching (attachment, version) alone cannot detect a substituted extraction.
        reads: list[ReadEvidenceOutput] = []
        pending = {item.evidence_id: item for item in items}
        for step in steps[2:]:
            if step.name != ToolName.READ_EVIDENCE or not isinstance(step.result, ReadEvidenceOutput):
                raise VerificationFailure("Expected a successful evidence read")
            actual = step.result.evidence
            if (step.arguments.get("runId") != context.run_id
                    or step.arguments.get("evidenceId") != actual.evidence_id
                    or step.arguments.get("version") != actual.version
                    or pending.pop(actual.evidence_id, None) != actual):
                raise VerificationFailure("Read does not match the requested snapshot entry")
            reads.append(step.result)

        if pending and context.remaining_tool_steps == 0:
            return abstain(context.run_id, "incomplete-snapshot", f"尚有 {len(pending)} 份证据未读取，请人工核对。")

        if self._policy is not None and (reads or pending):
            item, report = await self._policy.choose(
                context.run_id, case.case, reads, tuple(pending.values()), self._builder,
            )
            if self._observe is not None:
                gaps = tuple(gap.id for gap in report.gaps) if report else ()
                self._observe(PlanningStep(len(pending), gaps, item.evidence_id if item else None))
            if report is not None:
                return report
            if item is None:
                raise VerificationFailure("Empty model decision")
            return ToolCall(name=ToolName.READ_EVIDENCE, arguments={
                "evidenceId": item.evidence_id, "version": item.version,
            })

        working = self._builder.build(case.case, reads, select=relevant_statements)
        if working is None:
            return abstain(context.run_id, "context-limit", "相关材料超出上下文预算，请人工复核完整证据。")

        # A draft guides the next read. Unread material could still contradict it.
        draft = build_report(context.run_id, working.case, working.reads)
        item = next_attachment(pending.values(), draft.gaps) if pending else None
        if self._observe is not None:
            self._observe(PlanningStep(
                remaining=len(pending),
                gap_ids=tuple(gap.id for gap in draft.gaps),
                next_evidence_id=item.evidence_id if item else None,
            ))
        if item is None:
            return draft
        return ToolCall(
            name=ToolName.READ_EVIDENCE,
            arguments={"evidenceId": item.evidence_id, "version": item.version},
        )
