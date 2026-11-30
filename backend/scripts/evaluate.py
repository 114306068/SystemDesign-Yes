"""用人工標註的測試集，計算每個欄位的準確率。

用法（在 backend 資料夾下）：
    python scripts/evaluate.py              # 評估規則式分析
    python scripts/evaluate.py --llm        # 評估 AI 分析（需設定 ANTHROPIC_API_KEY）
    python scripts/evaluate.py --threshold 0.8

準確率低於門檻的欄位會列出來，建議先在管理後台停用，不在卡片上顯示。

計分方式：
- 判斷正確：狀態一致，且答案包含標註的數字與字詞
- 無法判斷：系統選擇不回答。不算正確，但另外統計，因為「不說」比「說錯」安全
- 判斷錯誤：顯示了答案，但答案是錯的（最需要避免的情況）
"""
import argparse
import json
import sys
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from app.analyzers.base import FieldSpec  # noqa: E402
from app.analyzers.rules import RuleAnalyzer  # noqa: E402
from app.classifier import classify  # noqa: E402
from app.config import settings  # noqa: E402
from app.seed import DOC_TYPES  # noqa: E402
from app.text_utils import html_to_text, normalize, numbers_in  # noqa: E402
from app.verifier import consensus, verify  # noqa: E402

GOLD = ROOT / "tests" / "goldset"
DEMO = ROOT / "app" / "demo" / "terms"
SPECS = {t["key"]: [FieldSpec(*f) for f in t["fields"]] for t in DOC_TYPES}
LABELS = {f[0]: f[1] for t in DOC_TYPES for f in t["fields"]}
NAMES = {t["key"]: t["name"] for t in DOC_TYPES}


def load(file: str) -> tuple[str, str]:
    if file.startswith("demo:"):
        return html_to_text((DEMO / file[5:]).read_text(encoding="utf-8"))
    text = (GOLD / file).read_text(encoding="utf-8")
    title, _, body = text.partition("\n")
    return title, body


def judge(answer, expected) -> str:
    if answer.status == "undetermined":
        return "abstain"
    if answer.status != expected["status"]:
        return "wrong"
    value = answer.value or ""
    for d in expected.get("digits", []):
        if d not in numbers_in(value):
            return "wrong"
    for word in expected.get("contains", []):
        if word not in value:
            return "wrong"
    return "correct"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--llm", action="store_true", help="使用 AI 分析（需要 ANTHROPIC_API_KEY）")
    parser.add_argument("--threshold", type=float, default=0.8)
    args = parser.parse_args()

    rules = RuleAnalyzer()
    ai = None
    if args.llm:
        if not settings.anthropic_api_key:
            sys.exit("請先設定 ANTHROPIC_API_KEY")
        from app.analyzers.llm import ClaudeAnalyzer

        ai = ClaudeAnalyzer(settings.anthropic_api_key, settings.anthropic_model)

    gold = json.loads((GOLD / "goldset.json").read_text(encoding="utf-8"))
    tally = defaultdict(lambda: defaultdict(int))
    class_ok = 0
    mistakes = []

    for doc in gold["documents"]:
        title, raw = load(doc["file"])
        text = normalize(raw)
        predicted_type = classify(title, text)
        class_ok += predicted_type == doc["doc_type"]
        fields = SPECS[doc["doc_type"]]  # 用正確類型評估欄位，避免分類錯誤連帶影響
        rule_answers = rules.analyze(text, doc["doc_type"], fields)
        if ai is None:
            answers = [verify(a, f, text, settings.max_quote_chars)[0] for a, f in zip(rule_answers, fields)]
        else:
            runs = []
            for _ in range(max(1, settings.consensus_runs)):
                raw_answers = ai.analyze(text, doc["doc_type"], fields, doc_type_name=NAMES[doc["doc_type"]])
                runs.append([verify(a, f, text, settings.max_quote_chars, rule_answer=r)[0]
                             for a, f, r in zip(raw_answers, fields, rule_answers)])
            answers = consensus(runs, fields)
        for ans, f in zip(answers, fields):
            expected = doc["expected"].get(f.key)
            if expected is None:
                continue
            outcome = judge(ans, expected)
            tally[f.key][outcome] += 1
            if outcome == "wrong":
                mistakes.append((doc["file"], LABELS[f.key], ans.status, ans.value, expected))

    total = defaultdict(int)
    print(f"分析方式：{'AI（' + settings.anthropic_model + '）' if ai else '規則式'}")
    print(f"文件分類正確：{class_ok}/{len(gold['documents'])}\n")
    print("| 欄位 | 正確 | 無法判斷 | 錯誤 | 準確率 |")
    print("| --- | --- | --- | --- | --- |")
    low = []
    for key in LABELS:
        t = tally.get(key)
        if not t:
            continue
        n = sum(t.values())
        acc = t["correct"] / n
        for k in ("correct", "abstain", "wrong"):
            total[k] += t[k]
        print(f"| {LABELS[key]} | {t['correct']} | {t['abstain']} | {t['wrong']} | {acc:.0%} |")
        if acc < args.threshold:
            low.append(LABELS[key])
    n = sum(total.values())
    print(f"| **合計** | {total['correct']} | {total['abstain']} | {total['wrong']} | {total['correct'] / n:.0%} |")
    print(f"\n顯示了答案但答案錯誤的比例：{total['wrong'] / n:.0%}")
    if mistakes:
        print("\n判斷錯誤的項目：")
        for file, label, status, value, expected in mistakes:
            print(f"- {file}｜{label}：系統回答 {status} {value or ''}，正確應為 {expected}")
    if low:
        print(f"\n準確率低於 {args.threshold:.0%} 的欄位（建議先在管理後台停用）：{'、'.join(low)}")


if __name__ == "__main__":
    main()
