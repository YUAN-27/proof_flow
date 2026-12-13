"""Plan a read-only investigation against the evidence snapshot pinned to a run."""

from proofflow_agent.planner.baseline import PlannerContext, ToolCall, VerificationFailure
from proofflow_agent.schemas.report import Gap, InvestigationReport
from proofflow_agent.skills.after_sales import build_report
from proofflow_agent.tools.models import GetCaseOutput, ListEvidenceOutput, ReadEvidenceOutput, ToolName


class EvidencePlanner:
    def __init__(self, *, case_id: str | None = None, snapshot: int | None = None) -> None:
        self._case_id = case_id
        self._snapshot = snapshot

    async def next_action(self, context: PlannerContext) -> ToolCall | InvestigationReport:
        steps = context.steps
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
        for index, step in enumerate(steps[2:]):
            if step.name != ToolName.READ_EVIDENCE or not isinstance(step.result, ReadEvidenceOutput):
                raise VerificationFailure("Expected a successful evidence read")
            if index >= len(items) or step.result.evidence != items[index]:
                raise VerificationFailure("Read does not match the requested snapshot entry")
            reads.append(step.result)

        if len(reads) == len(items):
            return build_report(context.run_id, case.case, reads)
        if context.remaining_tool_steps == 0:
            unread = len(items) - len(reads)
            return InvestigationReport(
                run_id=context.run_id, version=1, claims=(), actions=(),
                gaps=(Gap(id="incomplete-snapshot", description=f"尚有 {unread} 份证据未读取，请人工核对后再判断。"),),
            )
        item = items[len(reads)]
        return ToolCall(
            name=ToolName.READ_EVIDENCE,
            arguments={"evidenceId": item.evidence_id, "version": item.version},
        )
