"""原文驗證（grounded extraction）。

AI 或規則給出的每個答案，都要通過程式檢查才會顯示：
1. 引文必須逐字存在於條款原文（忽略空白差異）。
2. 答案裡的每個數字，都必須出現在引文裡。
3. 數字欄位再和規則式分析交叉比對，不一致就不顯示。

任何一項不通過，該欄位改為「無法判斷，請看原文」，並記下原因給管理員。
"""
import re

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
        if sa is None or sb is None:
            return False
        # 引文重疊，或引用的是同一句話，就算指向原文同一段
        return (sa[0] < sb[1] and sb[0] < sa[1]) or _sentence_of(sa, normalized) == _sentence_of(sb, normalized)
    return False


_SENTENCE_BREAK = re.compile(r"[。；！？!?;\n]")


def _sentence_of(span: tuple[int, int], normalized: str) -> tuple[int, int]:
    """引文所在句子的範圍（從前一個句號之後，到引文結束後的第一個句號）。"""
    start, end = span
    before = [m.end() for m in _SENTENCE_BREAK.finditer(normalized, 0, start)]
    after = _SENTENCE_BREAK.search(normalized, max(end - 1, start))
    return (before[-1] if before else 0, after.end() if after else len(normalized))


_GROUNDED = ("yes", "no", "value")


def consensus(
    runs: list[list[FieldAnswer]],
    fields: list[FieldSpec],
    normalized: str | None = None,
    rule_answers: list[FieldAnswer] | None = None,
) -> list[FieldAnswer]:
    """多次分析取共識。

    每次答案都一致就採用。不一致時，在不降低安全性的前提下仍盡量給出答案：
    1. 有一次的答案和規則式分析（已通過原文驗證）一致：採用那一次，兩種方法互相印證。
    2. 非是／否欄位：只有一次找到答案、而且引文已逐字對上原文，其他次只是沒找到
      （未提及或無法判斷）：採用找到的那一次。漏看不代表答案錯，引文已證明原文有寫。
    其他情況（例如兩次給出不同的答案，或是／否題答案相反）仍標為無法判斷。
    """
    if len(runs) == 1:
        return runs[0]
    out = []
    for i, f in enumerate(fields):
        answers = [run[i] for run in runs]
        first = answers[0]
        if all(_agree(first, a, f, normalized) for a in answers[1:]):
            out.append(first)
            continue
        rule = rule_answers[i] if rule_answers else None
        if rule is not None and rule.status in _GROUNDED:
            match = next((a for a in answers if a.status in _GROUNDED and _agree(a, rule, f, normalized)), None)
            if match is not None:
                out.append(match)
                continue
        grounded = [a for a in answers if a.status in _GROUNDED]
        # 沒有給出答案的那幾次，狀態只可能是未提及或無法判斷
        if f.kind != "yesno" and grounded and all(_agree(grounded[0], g, f, normalized) for g in grounded[1:]):
            out.append(grounded[0])
            continue
        out.append(FieldAnswer(f.key, "undetermined", note="多次分析的答案不一致"))
    return out
