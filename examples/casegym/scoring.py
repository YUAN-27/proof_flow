"""Deterministic text coverage and evidence citation metrics for CaseGym."""

from dataclasses import dataclass
from unicodedata import normalize

from proofflow_agent.adapters.casegym import CaseGymCase
from proofflow_agent.schemas.report import EvidenceReference, InvestigationReport


@dataclass(frozen=True, slots=True)
class Coverage:
    matched: tuple[str, ...]
    missing: tuple[str, ...]
    recall: float | None


@dataclass(frozen=True, slots=True)
class Score:
    expected_claims: Coverage
    expected_sources: Coverage
    forbidden_claims_found: tuple[str, ...]
    expected_gaps: Coverage
    citations_read: int
    citations_total: int
    citation_compliance: float | None


def _key(text: str) -> str:
    normalized = normalize("NFKC", text).casefold()
    return " ".join(normalized.split()).rstrip(".。!?").rstrip()


def _coverage(expected: tuple[str, ...], actual: set[str]) -> Coverage:
    expected_by_key = {_key(text): text for text in expected}
    matched = tuple(text for key, text in expected_by_key.items() if key in actual)
    missing = tuple(text for key, text in expected_by_key.items() if key not in actual)
    return Coverage(matched, missing, len(matched) / len(expected_by_key) if expected_by_key else None)


def score_report(
    case: CaseGymCase,
    report: InvestigationReport,
    read_versions: frozenset[EvidenceReference],
) -> Score:
    claims = {_key(claim.text) for claim in report.claims}
    gaps = {_key(gap.description) for gap in report.gaps}
    citations = tuple(reference for claim in report.claims for reference in claim.citations)
    grounded = sum(reference in read_versions for reference in citations)
    # An unrelated document can be in the read set. Check each annotated claim independently.
    supported = set()
    for text, required in case.expected_sources.items():
        matches = [claim for claim in report.claims if _key(claim.text) == _key(text)]
        if matches and all(set(claim.citations) == set(required) for claim in matches):
            supported.add(_key(text))
    return Score(
        expected_claims=_coverage(case.expected_claims, claims),
        expected_sources=_coverage(tuple(case.expected_sources), supported),
        forbidden_claims_found=_coverage(case.forbidden_claims, claims).matched,
        expected_gaps=_coverage(case.expected_gaps, gaps),
        citations_read=grounded,
        citations_total=len(citations),
        citation_compliance=grounded / len(citations) if citations else None,
    )
