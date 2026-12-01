"""原文驗證（grounded extraction）。

AI 或規則給出的每個答案，都要通過程式檢查才會顯示：
1. 引文必須逐字存在於條款原文（忽略空白差異）。
2. 答案裡的每個數字，都必須出現在引文裡。
3. 數字欄位再和規則式分析交叉比對，不一致就不顯示。

任何一項不通過，該欄位改為「無法判斷，請看原文」，並記下原因給管理員。
"""
from .analyzers.base import FieldAnswer, FieldSpec
from .text_utils import compact, locate, locate_quote, numbers_in


def verify(
    answer: FieldAnswer,
    field: FieldSpec,
    normalized: str,
    max_quote: int,
    rule_answer: FieldAnswer | None = None,
) -> tuple[FieldAnswer, int | None]:
    """回傳 (驗證後的答案, 引文起始位置)。"""
    if answer.status not in ("yes", "no", "value"):
        return FieldAnswer(answer.key, answer.status, note=answer.note), None

    if not answer.quote:
        return _reject(answer, "沒有提供原文引文"), None

    span = locate_quote(answer.quote, normalized)
    if span is None:
        return _reject(answer, "引文不在條款原文中"), None
    start, end = span

    if answer.status == "value":
        if not answer.value:
            return _reject(answer, "沒有提供答案內容"), None
        quote_compact = compact(normalized[start:end])
        for n in numbers_in(answer.value):
            if n not in quote_compact.replace(",", ""):
                return _reject(answer, f"答案中的數字 {n} 不在引文中"), None

    if field.numeric and rule_answer is not None and rule_answer.status == "value" and answer.status == "value":
        ai_numbers = set(numbers_in(answer.value))
        rule_numbers = set(numbers_in(rule_answer.value))
        if ai_numbers and rule_numbers and ai_numbers.isdisjoint(rule_numbers):
            return _reject(answer, "AI 與規則比對的數字不一致"), None

    # 只保存短引文（資料最小化），而且保存的是原文中的真實片段
    stored_quote = normalized[start : min(end, start + max_quote)]
    return (
        FieldAnswer(answer.key, answer.status, value=answer.value, quote=stored_quote, extra=answer.extra),
        start,
    )


def _reject(answer: FieldAnswer, reason: str) -> FieldAnswer:
    return FieldAnswer(answer.key, "undetermined", note=reason)


def _agree(a: FieldAnswer, b: FieldAnswer, field: FieldSpec, normalized: str | None) -> bool:
    """兩次分析的答案是否一致。

    狀態不同（例如一次說「是」、一次說「否」或「未提及」）一律算不一致。
    「值」的欄位，AI 每次的用字會有些微差異，所以不要求逐字相同：
    - 數字欄位：答案中的數字相同就算一致
    - 文字欄位：兩次引用的是原文同一段（引文位置重疊）就算一致
    """
    if a.same_answer(b):
        return True
    if a.status != b.status or a.status != "value":
        return False
    if field.numeric:
        na, nb = set(numbers_in(a.value)), set(numbers_in(b.value))
        return bool(na) and na == nb
    if normalized and a.quote and b.quote:
        sa, sb = locate(a.quote, normalized), locate(b.quote, normalized)
        return sa is not None and sb is not None and sa[0] < sb[1] and sb[0] < sa[1]
    return False


def consensus(runs: list[list[FieldAnswer]], fields: list[FieldSpec], normalized: str | None = None) -> list[FieldAnswer]:
    """多次分析取共識：每次答案都一致才採用，否則標為無法判斷。"""
    if len(runs) == 1:
        return runs[0]
    out = []
    for i, f in enumerate(fields):
        answers = [run[i] for run in runs]
        first = answers[0]
        if all(_agree(first, a, f, normalized) for a in answers[1:]):
            out.append(first)
        else:
            out.append(FieldAnswer(f.key, "undetermined", note="多次分析的答案不一致"))
    return out
