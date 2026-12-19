"""Conservative after-sales rules. Only affirmative evidence can support a claim."""

import re
from collections.abc import Iterable
from dataclasses import dataclass, field
from unicodedata import normalize

from proofflow_agent.schemas.report import (
    Claim,
    EvidenceReference,
    Gap,
    InvestigationReport,
    RequestEvidenceAction,
)
from proofflow_agent.tools.models import CaseSnapshot, EvidenceVersion, ReadEvidenceOutput


# Match complete statements so a question, a negation or a tentative reading cannot
# be promoted to a fact by matching a substring. Preserve identifier case.
_IDENTIFIER = r"([A-Za-z0-9][A-Za-z0-9_-]{1,63})"
_SERIAL = r"(?:序列号|机身码)"
_ORDER = re.compile(
    r"(?:订单(?:记录|显示|中)?|购买记录(?:中)?(?:写明|显示)?)(?:这台)?(?:的)?(?:设备|机器)?(?:的)?"
    + _SERIAL + r"(?:为|是|:)?\s*" + _IDENTIFIER
)
_DEVICE = re.compile(
    r"(?:客服复核)?(?:实收|(?:实际)?收到的|收货)?(?:设备|机器|机身)"
    r"(?:,?(?:标签|铭牌)(?:上)?)?(?:,|的)?(?:清晰|显示)?" + _SERIAL + r"(?:为|是|:)?\s*" + _IDENTIFIER
)
_PARCEL = r"补发(?:件|单号)(?:\s*[为是:])?\s*" + _IDENTIFIER + r"(?:\s*,)?\s*"
_CONFIRMATION = r"(?:客户|用户)确认(?:已?收到)?" + _PARCEL
_RULES = {
    "order": _ORDER,
    "device": _DEVICE,
    "signed": re.compile(r"(?:(?:承运商|物流)(?:记录显示|显示|记录):?)?" + _PARCEL + r"已(?:由收件人)?签收"),
    "accepted": re.compile(_CONFIRMATION + r"型号正确(?:且|,|并且)\s*试用正常"),
    "rejected": re.compile(_CONFIRMATION + r"(?:型号不符|型号错误|(?:型号正确(?:但|,)\s*)?试用异常)"),
}


def statement_fact(sentence: str) -> tuple[str, str] | None:
    """Match one affirmative statement, keeping its subject and outcome together."""
    text = normalize("NFKC", sentence).strip().removesuffix(".")
    for kind, pattern in _RULES.items():
        if match := pattern.fullmatch(text):
            if match[1].upper() in {"UNKNOWN", "NULL", "NONE", "TBD", "NA"}:
                return None
            return kind, match[1]
    return None


type Sources = dict[str, list[EvidenceReference]]


@dataclass
class _Findings:
    claims: list[Claim] = field(default_factory=list)
    gaps: list[Gap] = field(default_factory=list)
    actions: list[RequestEvidenceAction] = field(default_factory=list)

    def request(self, key: str, missing: str, instruction: str) -> None:
        self.gaps.append(Gap(id=key, description=missing))
        self.actions.append(RequestEvidenceAction(gap_id=key, description=instruction))

    def serial(self, sources: Sources, *, order: bool) -> str | None:
        label = "订单记录" if order else "实收设备"
        if len(sources) == 1:
            value, refs = next(iter(sources.items()))
            self.claims.append(Claim(text=f"{label}序列号为 {value}", citations=tuple(refs)))
            return value
        if len(sources) > 1:
            self.request(
                "order-conflict" if order else "device-conflict",
                f"{label}提供了多个序列号，无法唯一确定",
                f"请核对{label}中的序列号，并标明本次争议涉及的设备。",
            )
        elif order:
            self.request("order-serial", "带序列号的订单记录", "请提供显示订单号及设备序列号的原始订单记录。")
        else:
            self.request("device-serial", "实收设备的可读序列号照片", "请补拍实收设备的完整标签，确保序列号清晰可见。")
        return None

    def replacements(self, signed: Sources, accepted: Sources, rejected: Sources) -> None:
        parcels = sorted(signed.keys() | accepted.keys() | rejected.keys())
        if not parcels:
            self.request("tracking", "补发件物流与验收记录", "请提供补发单号、物流签收记录及客户验收反馈。")
        for parcel in parcels:
            if parcel in signed:
                self.claims.append(Claim(text=f"补发件 {parcel} 已签收", citations=tuple(signed[parcel])))
            else:
                self.request(
                    f"signed-{parcel}", f"补发件 {parcel} 的签收记录", f"请提供补发件 {parcel} 的物流签收凭证。",
                )
            if parcel in rejected:
                issue = "验收记录互相矛盾" if parcel in accepted else "客户反馈验收异常"
                self.request(
                    f"review-{parcel}", f"补发件 {parcel} 的{issue}",
                    f"请人工复核补发件 {parcel} 的型号、试用结果和客户反馈。",
                )
            elif parcel in accepted:
                subject = "补发件" if len(parcels) == 1 else f"补发件 {parcel} "
                self.claims.append(Claim(
                    text=f"客户确认{subject}型号正确且试用正常", citations=tuple(accepted[parcel]),
                ))
            else:
                self.request(
                    f"accepted-{parcel}", f"补发件 {parcel} 的验收反馈", f"请客户确认补发件 {parcel} 的型号和试用情况。",
                )


def relevant_statements(text: str) -> Iterable[str]:
    # Keep the same statement boundaries as the extraction rules, including
    # questions and negations. File names are scheduling hints only.
    for sentence in re.split(r"[。;!\r\n]+", normalize("NFKC", text)):
        if re.search(_SERIAL, sentence) or "补发" in sentence:
            yield sentence.strip()


_HINTS = {
    "order": ("订单", "下单", "order", "invoice"),
    "device": ("实收", "机身", "铭牌", "标签", "设备", "photo", "device"),
    "signed": ("物流", "运单", "签收", "快递", "tracking", "delivery"),
    "accepted": ("验收", "反馈", "聊天", "客服", "试用", "confirmation", "chat"),
}


def next_attachment(items: Iterable[EvidenceVersion], gaps: tuple[Gap, ...]) -> EvidenceVersion:
    """Re-evaluate unresolved questions after each read. Ties preserve snapshot order."""
    needs: list[tuple[str, str]] = []
    for gap in gaps:
        kind, _, detail = gap.id.partition("-")
        if kind == "tracking":
            needs.extend([("signed", ""), ("accepted", "")])
        elif kind in ("order", "device"):
            needs.append((kind, ""))
        elif kind in ("signed", "accepted", "review"):
            needs.append(("accepted" if kind == "review" else kind, detail.casefold()))

    def priority(item: EvidenceVersion) -> int:
        name = normalize("NFKC", item.filename).casefold()
        best = 0
        for kind, parcel in needs:
            category = any(word in name for word in _HINTS[kind])
            matched = bool(parcel and re.search(r"(?<![a-z0-9])" + re.escape(parcel) + r"(?![a-z0-9])", name))
            best = max(best, 2 * matched + category)
        return best

    return max(items, key=priority)


@dataclass(frozen=True)
class Observation:
    read_index: int
    kind: str
    value: str


def build_report(
    run_id: str, case: CaseSnapshot, reads: Iterable[ReadEvidenceOutput], *,
    observations: Iterable[Observation] = (),
) -> InvestigationReport:
    orders: Sources = {}
    devices: Sources = {}
    signed: Sources = {}
    accepted: Sources = {}
    rejected: Sources = {}
    by_kind = {"order": orders, "device": devices, "signed": signed, "accepted": accepted, "rejected": rejected}
    # The case title and description can select a question, never answer it.
    topic = f"{case.title} {case.description or ''}"
    check_serial = bool(re.search(_SERIAL, topic))
    check_replacement = "补发" in topic
    references = []
    for read in reads:
        citation = EvidenceReference(evidence_id=read.evidence.evidence_id, version=read.evidence.version)
        references.append(citation)
        text = normalize("NFKC", read.text)
        check_serial |= bool(re.search(_SERIAL, text))
        check_replacement |= "补发" in text
        for sentence in re.split(r"[。;!\r\n]+", text):
            if fact := statement_fact(sentence):
                kind, number = fact
                refs = by_kind[kind].setdefault(number, [])
                if citation not in refs:
                    refs.append(citation)

    # Model evidence can supplement but never erase a rule-detected conflict.
    for item in observations:
        citation = references[item.read_index]
        refs = by_kind[item.kind].setdefault(item.value, [])
        if citation not in refs:
            refs.append(citation)
        check_serial |= item.kind in ("order", "device")
        check_replacement |= item.kind in ("signed", "accepted", "rejected")

    findings = _Findings()
    if check_serial:
        order = findings.serial(orders, order=True)
        device = findings.serial(devices, order=False)
        if order and device:
            comparison = "一致" if order == device else "不一致"
            findings.claims.append(Claim(
                text=f"订单与实收设备序列号{comparison}",
                citations=tuple(dict.fromkeys(orders[order] + devices[device])),
            ))
    if check_replacement:
        findings.replacements(signed, accepted, rejected)
    if not check_serial and not check_replacement:
        findings.gaps.append(Gap(id="manual-review", description="现有材料无法自动判定争议类型，请人工核对。"))
    return InvestigationReport(
        run_id=run_id, version=1, claims=tuple(findings.claims),
        gaps=tuple(findings.gaps), actions=tuple(findings.actions),
    )
