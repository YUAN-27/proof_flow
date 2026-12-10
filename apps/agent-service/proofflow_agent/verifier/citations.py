"""Verify that every reported citation is backed by an exact version read in the run."""

from dataclasses import dataclass
from typing import Protocol

from proofflow_agent.schemas.report import EvidenceReference, InvestigationReport


@dataclass(frozen=True, slots=True)
class UnverifiedCitation:
    claim_index: int
    reference: EvidenceReference


class EvidenceVerifier(Protocol):
    def verify(
        self, report: InvestigationReport, read_versions: frozenset[EvidenceReference]
    ) -> tuple[UnverifiedCitation, ...]: ...


class ExactVersionVerifier:
    def verify(
        self, report: InvestigationReport, read_versions: frozenset[EvidenceReference]
    ) -> tuple[UnverifiedCitation, ...]:
        return tuple(
            UnverifiedCitation(claim_index=index, reference=reference)
            for index, claim in enumerate(report.claims)
            for reference in claim.citations
            if reference not in read_versions
        )
