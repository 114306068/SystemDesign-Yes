"""文件分類（DFD 2.2）：用關鍵字計分決定條款類型。

標題的權重比內文高；分類是確定性的，同一份條款每次結果都一樣。
"""
import re

TYPE_KEYWORDS: dict[str, list[tuple[str, int]]] = {
    "joint_marketing": [
        ("共同行銷", 6), ("交互運用", 5), ("共享成員", 5), ("子公司間", 3), ("行銷資料", 4),
        ("關係企業", 2), ("行銷", 1),
    ],
    "transaction": [
        ("退票", 4), ("退款", 3), ("退貨", 3), ("退費", 3), ("取消", 2), ("購票", 3),
        ("訂票", 3), ("手續費", 2), ("改票", 3), ("交易", 1),
    ],
    "privacy": [
        ("個人資料", 3), ("隱私", 4), ("個資", 3), ("蒐集", 2), ("Cookie", 2), ("特定目的", 2),
    ],
    "membership": [
        ("會員條款", 5), ("服務條款", 4), ("使用條款", 4), ("會員", 2), ("帳號", 2),
        ("自動續約", 3), ("停權", 2),
    ],
}

# 分數相同時的優先順序：共同行銷條款常也寫到「個人資料」，所以排在前面
PRIORITY = ["joint_marketing", "transaction", "privacy", "membership"]


def _score(text: str, weight: int) -> dict[str, int]:
    scores = {}
    for doc_type, words in TYPE_KEYWORDS.items():
        s = 0
        for word, w in words:
            s += min(len(re.findall(re.escape(word), text)), 5) * w * weight
        scores[doc_type] = s
    return scores


def classify(title: str, text: str) -> str:
    title_scores = _score(title or "", 4)
    body_scores = _score((text or "")[:4000], 1)
    total = {k: title_scores[k] + body_scores[k] for k in TYPE_KEYWORDS}
    best = max(PRIORITY, key=lambda k: (total[k], -PRIORITY.index(k)))
    if total[best] == 0:
        return "membership"
    return best
