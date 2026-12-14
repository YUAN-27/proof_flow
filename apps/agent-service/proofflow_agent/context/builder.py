"""Bound the material passed to the skill without changing checkpoint history."""

from collections.abc import Callable, Iterable
from dataclasses import dataclass

from proofflow_agent.schemas.report import AgentModel
from proofflow_agent.tools.models import CaseSnapshot, ReadEvidenceOutput


class EvidenceContext(AgentModel):
    case: CaseSnapshot
    reads: tuple[ReadEvidenceOutput, ...]


@dataclass(frozen=True, slots=True)
class ContextBudget:
    max_tokens: int = 8192
    reserve_tokens: int = 1024

    def __post_init__(self) -> None:
        if not 0 <= self.reserve_tokens < self.max_tokens:
            raise ValueError("The token budget must leave room for input")

    @property
    def available(self) -> int:
        return self.max_tokens - self.reserve_tokens


def utf8_cost(text: str) -> int:
    """Conservative byte estimate until a model-specific tokenizer is supplied."""
    return len(text.encode("utf-8"))


class ContextBuilder:
    def __init__(
        self,
        budget: ContextBudget = ContextBudget(),
        *,
        count_tokens: Callable[[str], int] = utf8_cost,
    ) -> None:
        self.budget = budget
        self._count = count_tokens

    def fits(self, text: str) -> bool:
        cost = self._count(text)
        if cost < 0:
            raise ValueError("Negative token count")
        return cost <= self.budget.available

    def build(
        self,
        case: CaseSnapshot,
        reads: Iterable[ReadEvidenceOutput],
        *,
        select: Callable[[str], Iterable[str]],
    ) -> EvidenceContext | None:
        """Keep whole relevant statements and their provenance or abstain.

        An omitted relevant statement might contradict an earlier one. Never pass
        a prefix of an oversized statement or a partial selection to the skill.
        """
        selected = []
        for read in reads:
            statements = dict.fromkeys(select(read.text))
            if statements:
                selected.append(read.model_copy(update={"text": "。".join(statements)}))
        context = EvidenceContext(case=case, reads=tuple(selected))
        return context if self.fits(context.model_dump_json(by_alias=True)) else None
