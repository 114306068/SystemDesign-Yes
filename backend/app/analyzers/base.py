from dataclasses import dataclass, field
from typing import Protocol

STATUSES = ("yes", "no", "value", "not_mentioned", "undetermined")


@dataclass
class FieldSpec:
    key: str
    label: str
    question: str
    kind: str  # yesno / value / text / list
    numeric: bool = False


@dataclass
class FieldAnswer:
    key: str
    status: str
    value: str | None = None
    quote: str | None = None
    note: str | None = None
    extra: dict = field(default_factory=dict)

    def same_answer(self, other: "FieldAnswer") -> bool:
        if self.status != other.status:
            return False
        if self.status in ("value",):
            return _norm(self.value) == _norm(other.value)
        return True


def _norm(v: str | None) -> str:
    return "".join((v or "").split())


class Analyzer(Protocol):
    name: str

    def analyze(self, text: str, doc_type: str, fields: list[FieldSpec]) -> list[FieldAnswer]:
        ...
