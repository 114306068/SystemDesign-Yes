"""AI 分析器（DFD 2.4）：請 Claude 逐欄位回答，並且每個答案都要附上原文引文。

AI 只能填固定欄位、只能回答固定狀態，自由文字越少，捏造的空間越小。
AI 的輸出之後一律交給 verifier 用程式驗證，不直接相信。
"""
import json
import re

from .base import STATUSES, FieldAnswer, FieldSpec

SYSTEM_PROMPT = """你是條款摘錄助手。你只能根據使用者提供的條款原文回答，不能使用外部知識，也不能給建議。

對每個欄位，回傳以下其中一種 status：
- "yes"：條款明確寫了是
- "no"：條款明確寫了否
- "value"：條款寫了一個具體的值（金額、期限、名單、簡短描述）
- "not_mentioned"：條款沒有提到
- "undetermined"：條款有提到但寫得模糊、互相矛盾，無法確定

規則：
1. status 為 yes、no、value 時，必須提供 quote：從原文逐字複製的一段連續文字，不超過 80 個字，不可改寫、不可合併多段、不可使用省略號。
2. value 欄位用條款裡的原始數字與用語，不要換算，不要加上原文沒有的數字；盡量簡短（30 字以內），名單用「、」分隔。
3. 條款有寫清楚就直接回答 yes、no 或 value，不需要條款用和問題一模一樣的字眼；可以從同一段文字直接讀出的意思也算寫清楚。
4. 只有在條款寫法模糊或前後矛盾時才回答 undetermined；條款完全沒寫才回答 not_mentioned。不要猜測條款沒寫的內容。
5. 只輸出 JSON，不要有其他文字。"""


def build_prompt(text: str, doc_type_name: str, fields: list[FieldSpec]) -> str:
    field_lines = "\n".join(
        f'- key="{f.key}"，問題：{f.question}（回答形式：{f.kind}）' for f in fields
    )
    return f"""文件類型：{doc_type_name}

請回答以下欄位：
{field_lines}

輸出格式：
{{"fields": [{{"key": "...", "status": "...", "value": "... 或 null", "quote": "... 或 null"}}]}}

<條款原文>
{text}
</條款原文>"""


def parse_response(raw: str, fields: list[FieldSpec]) -> list[FieldAnswer]:
    match = re.search(r"\{.*\}", raw, re.DOTALL)
    if not match:
        raise ValueError("AI 回應中找不到 JSON")
    data = json.loads(match.group(0))
    by_key = {}
    for item in data.get("fields", []):
        key = item.get("key")
        status = item.get("status")
        if status not in STATUSES:
            status = "undetermined"
        value = item.get("value")
        if isinstance(value, list):
            value = "、".join(str(v) for v in value)
        by_key[key] = FieldAnswer(
            key=key,
            status=status,
            value=None if value in (None, "null", "") else str(value),
            quote=item.get("quote") or None,
        )
    return [by_key.get(f.key, FieldAnswer(f.key, "undetermined", note="AI 沒有回答此欄位")) for f in fields]


class ClaudeAnalyzer:
    def __init__(self, api_key: str, model: str, effort: str | None = "low"):
        import anthropic

        self.client = anthropic.Anthropic(api_key=api_key)
        self.model = model
        self.effort = effort
        self.name = f"llm:{model}"

    def analyze(self, text: str, doc_type: str, fields: list[FieldSpec], doc_type_name: str = "") -> list[FieldAnswer]:
        message = self.client.messages.create(
            model=self.model,
            # 新版模型會先思考再回答，思考也算在 max_tokens 內，要留夠空間，否則 JSON 會被截斷。
            # 注意：新版模型不接受 temperature 等取樣參數（會回傳 400），不要加。
            max_tokens=16000,
            # 摘錄工作不需要長時間思考；effort 越低回應越快
            **({"output_config": {"effort": self.effort}} if self.effort else {}),
            system=SYSTEM_PROMPT,
            messages=[{"role": "user", "content": build_prompt(text, doc_type_name or doc_type, fields)}],
        )
        if message.stop_reason == "refusal":
            raise RuntimeError("AI 拒絕分析這份文件")
        if message.stop_reason == "max_tokens":
            raise RuntimeError("AI 回應太長被截斷")
        raw = "".join(block.text for block in message.content if getattr(block, "type", "") == "text")
        return parse_response(raw, fields)
