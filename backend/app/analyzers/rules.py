"""規則式分析器。

兩個用途：
1. 沒有設定 AI 金鑰時，作為唯一的分析器（離線也能展示）。
2. 有 AI 時，用來交叉比對金額、期限等數字欄位。

每個判斷都回傳一段原文引文，引文一定是原文的連續片段。
"""
import re

from ..text_utils import sentences
from .base import FieldAnswer, FieldSpec

QUOTE_LIMIT = 80

_MONEY = r"(?:新臺幣|新台幣|NT\$)?\s*\d[\d,]*\s*元"
_PERCENT = r"(?:百分之\s*\d+|\d+(?:\.\d+)?\s*%)"
_DURATION = r"\d+\s*(?:分鐘|小時|個工作天|工作天|日|天|個月|年)"
_NEG = r"(?:不得|不可|不能|恕不|不予|不受理|不接受|無法)"
# 公司名稱前常見的非名稱字詞
_PREFIX = re.compile(
    r"^(?:您同意|本人同意|同意|包括|包含|例如|如|為|及|與|和|暨|以及|提供予|提供給|由|將|下列|即|含|"
    r"關係企業|子公司|共享成員|合作夥伴)+"
)


def _window(sentence: str, span: tuple[int, int], limit: int = QUOTE_LIMIT) -> str:
    """回傳句子中包含 span 的片段，長度不超過 limit。"""
    if len(sentence) <= limit:
        return sentence
    start, end = span
    pad = max(0, (limit - (end - start)) // 2)
    lo = max(0, start - pad)
    hi = min(len(sentence), lo + limit)
    lo = max(0, hi - limit)
    return sentence[lo:hi]


def _is_heading(s: str) -> bool:
    """標題（例如「四、國際傳輸」）不能當作判斷依據。"""
    return len(s) <= 16 and not re.search(r"[。；;!?！？]$", s)


def _text_value(s: str, limit: int = 60) -> str:
    return s if len(s) <= limit else s[: limit - 1] + "…"


def _find(sents: list[str], must: str, pattern: str, exclude: str | None = None):
    """找第一個同時符合 must 與 pattern 的句子（略過標題）。回傳 (句子, match)。"""
    must_re = re.compile(must)
    pat_re = re.compile(pattern)
    for s in sents:
        if _is_heading(s) or not must_re.search(s):
            continue
        if exclude and re.search(exclude, s):
            continue
        m = pat_re.search(s)
        if m:
            return s, m
    return None, None


def _unique(items: list[str]) -> list[str]:
    seen, out = set(), []
    for i in items:
        if i not in seen:
            seen.add(i)
            out.append(i)
    return out


class RuleAnalyzer:
    name = "rules"

    def analyze(self, text: str, doc_type: str, fields: list[FieldSpec]) -> list[FieldAnswer]:
        sents = sentences(text)
        answers = []
        for f in fields:
            fn = getattr(self, f"_f_{f.key}", None)
            ans = fn(sents) if fn else None
            answers.append(ans or FieldAnswer(f.key, "not_mentioned"))
        return answers

    # ---------- 交易／退款 ----------

    def _f_can_cancel(self, sents):
        s, m = _find(
            sents,
            r"退票|退款|取消|退貨|退費",
            r"(?:得|可|可以|受理|辦理|申請)[^。；]{0,10}(?:退票|退款|取消|退貨|退費)|(?:退票|退款|退貨|退費)[^。；]{0,6}(?:手續費|期限|方式)",
            exclude=_NEG + r".{0,8}(?:退票|退款|取消|退貨|退費)",
        )
        if s:
            return FieldAnswer("can_cancel", "yes", quote=_window(s, m.span()))
        s, m = _find(sents, r"退票|退款|取消|退貨|退費", _NEG + r".{0,8}(?:退票|退款|取消|退貨|退費)")
        if s:
            return FieldAnswer("can_cancel", "no", quote=_window(s, m.span()))
        return None

    def _f_cancel_deadline(self, sents):
        pattern = (
            r"(?:出發|發車|開車|乘車|使用|入住|活動|演出|取貨|收到商品|到貨|交易)[^。；]{0,8}?"
            r"(?:前|後)\s*" + _DURATION + r"|" + _DURATION + r"\s*(?:前|內)"
        )
        s, m = _find(sents, r"退票|退款|取消|退貨|退費|解除", pattern)
        if s:
            return FieldAnswer("cancel_deadline", "value", value=m.group(0).strip(), quote=_window(s, m.span()))
        return None

    def _f_cancel_fee(self, sents):
        s, m = _find(sents, r"手續費|服務費|違約金", r"(?:免收|免付|不收取?)[^。；]{0,4}(?:手續費|服務費)")
        free = (s, m)
        s, m = _find(sents, r"手續費|服務費|違約金", "(?:每[張筆件次人])?\\s*(?:" + _MONEY + "|" + _PERCENT + ")",
                     exclude=r"^[^。]*(?:颱風|天災|不可抗力)")
        if s:
            return FieldAnswer("cancel_fee", "value", value=re.sub(r"\s+", " ", m.group(0)).strip(),
                               quote=_window(s, m.span()))
        if free[0]:
            return FieldAnswer("cancel_fee", "value", value="免收", quote=_window(free[0], free[1].span()))
        return None

    # 業者端取消活動（「取消演出」「航班取消」「停辦課程」）；不含消費者自己「取消訂單」
    _EVENT_CANCEL = (
        r"(?:取消|停辦|停止|延期)\s*(?:演出|活動|課程|航班|班次|場次|表演|比賽)"
        r"|(?:演出|活動|課程|航班|班次|場次|表演|比賽)\s*(?:取消|停辦|延期)"
    )

    def _f_cancel_exceptions(self, sents):
        s, m = _find(
            sents,
            r"颱風|天災|不可抗力|停駛|取消|延誤|地震|停辦|延期",
            r"(?:颱風|天災|不可抗力|停駛|延誤|地震|" + self._EVENT_CANCEL + r")"
            r"[^。；]{0,40}(?:免收|免付|全額|不收|另行)",
        )
        if s:
            return FieldAnswer("cancel_exceptions", "value", value=_text_value(s),
                               quote=_window(s, m.span()))
        return None

    # ---------- 個資 ----------

    _DATA_WORDS = [
        "姓名", "身分證", "出生年月日", "生日", "性別", "電話", "手機", "地址", "電子郵件", "Email",
        "信用卡", "帳戶", "消費紀錄", "交易紀錄", "位置", "IP", "Cookie", "裝置", "職業", "財務",
        "護照", "乘車紀錄", "瀏覽紀錄", "病歷", "健康", "生物特徵",
    ]

    def _f_data_collected(self, sents):
        for s in sents:
            if _is_heading(s) or ("蒐集" not in s and "收集" not in s):
                continue
            found = [w for w in self._DATA_WORDS if w.lower() in s.lower()]
            if len(found) >= 2:
                first = min(s.lower().find(w.lower()) for w in found)
                return FieldAnswer("data_collected", "value", value="、".join(_unique(found)),
                                   quote=_window(s, (first, first + 1)))
        return None

    _RECIPIENTS = [
        "關係企業", "子公司", "合作廠商", "合作夥伴", "委外廠商", "受託廠商", "第三人", "第三方",
        "母公司", "金融機構", "支付業者", "物流業者", "廣告合作", "政府機關",
    ]

    def _f_shared_with(self, sents):
        for s in sents:
            if _is_heading(s) or not re.search(r"提供|分享|揭露|傳輸|交付|共享", s):
                continue
            negated = re.search(r"(?:不會|不得|絕不)[^。；]{0,8}(?:提供|分享|揭露)", s)
            if negated and not re.search(r"但|除", s):
                continue
            found = [w for w in self._RECIPIENTS if w in s]
            if negated and found:
                # 「不會提供予第三人，但依法令要求者除外」：回答整句，避免被讀成「會分享給第三人」
                return FieldAnswer("shared_with", "value", value=_text_value(s), quote=_window(s, negated.span()))
            if found:
                first = min(s.find(w) for w in found)
                return FieldAnswer("shared_with", "value", value="、".join(_unique(found)),
                                   quote=_window(s, (first, first + 1)))
        return None

    def _f_retention(self, sents):
        s, m = _find(
            sents,
            r"保存|保留|儲存",
            r"(?:保存|保留|儲存)[^。；]{0,25}?(?:" + _DURATION + r"|特定目的消失|存續期間|期間屆滿|依法令規定)",
        )
        if s:
            return FieldAnswer("retention", "value", value=m.group(0), quote=_window(s, m.span()))
        return None

    _ABROAD = r"境外|國外|海外|跨境|國際傳輸|其他國家"
    _COUNTRIES = (
        r"日本|美國|新加坡|香港|澳門|中國|大陸|韓國|南韓|歐盟|歐洲|愛爾蘭|德國|英國|法國|荷蘭|"
        r"澳洲|加拿大|印度|越南|泰國|馬來西亞|菲律賓|印尼"
    )
    # 「伺服器位於日本」「資料儲存於位於新加坡的資料中心」這類直接寫地點的說法
    _STORED_AT = r"(?:伺服器|主機|資料中心|雲端|資料|個人資料)[^。；]{0,15}(?:位於|設於|存放於|儲存於|傳輸至|傳送至)"

    def _f_cross_border(self, sents):
        s, m = _find(sents, self._ABROAD + "|" + self._COUNTRIES,
                     r"(?:不會|不得|未)[^。；]{0,15}(?:" + self._ABROAD + "|" + self._COUNTRIES + ")")
        if s:
            return FieldAnswer("cross_border", "no", quote=_window(s, m.span()))
        s, m = _find(sents, self._ABROAD, self._ABROAD)
        if s:
            return FieldAnswer("cross_border", "yes", quote=_window(s, m.span()))
        s, m = _find(sents, self._COUNTRIES, self._STORED_AT + r"[^。；]{0,10}?(?:" + self._COUNTRIES + ")")
        if s:
            return FieldAnswer("cross_border", "yes", quote=_window(s, m.span()))
        return None

    # ---------- 共同行銷 ----------

    _COMPANY = re.compile(
        r"[一-鿿A-Za-z]{2,16}?(?:股份有限公司|有限公司)"
    )

    def _f_partners(self, sents):
        names, first_sent, first_span = [], None, None
        for s in sents:
            if _is_heading(s):
                continue
            # 「A 公司將資料提供予 B、C」：A 是提供者，不是分享對象，只看「提供予」之後的部分
            giver = re.search(r"提供予|提供給|分享予|分享給|交互運用於", s)
            offset = giver.end() if giver else 0
            for m in self._COMPANY.finditer(s[offset:]):
                name = _PREFIX.sub("", m.group(0))
                if len(name) < 6:
                    continue
                names.append(name)
                if first_sent is None:
                    first_sent, first_span = s, (m.start() + offset, m.end() + offset)
        names = _unique(names)
        if names:
            return FieldAnswer("partners", "value", value="、".join(names),
                               quote=_window(first_sent, first_span), extra={"count": len(names)})
        s, m = _find(sents, r"共同行銷|交互運用", r"(?:關係企業|子公司|共享成員)")
        if s:
            return FieldAnswer("partners", "value", value=m.group(0), quote=_window(s, m.span()))
        return None

    def _f_can_refuse(self, sents):
        s, m = _find(sents, r"不同意|拒絕|不勾選", r"(?:不同意|拒絕|未勾選|不勾選)[^。；]{0,15}(?:不影響|不會影響|仍可|仍得)")
        if s:
            return FieldAnswer("can_refuse", "yes", quote=_window(s, m.span()))
        s, m = _find(sents, r"不同意|拒絕", r"(?:不同意|拒絕)[^。；]{0,15}(?:無法|不得|將不予|不能)")
        if s:
            return FieldAnswer("can_refuse", "no", quote=_window(s, m.span()))
        s, m = _find(sents, r"拒絕|撤回|退出|停止", r"(?:得|可|可以)(?:隨時)?[^。；]{0,4}(?:拒絕|撤回|退出|停止)")
        if s:
            return FieldAnswer("can_refuse", "yes", quote=_window(s, m.span()))
        return None

    def _f_withdraw_method(self, sents):
        s, m = _find(
            sents,
            r"撤回|退出|停止|拒絕|變更",
            r"(?:客服|專線|電話|網路銀行|行動銀行|臨櫃|分行|網站|App|APP|電子郵件|0800[-\d]*)",
        )
        if s:
            return FieldAnswer("withdraw_method", "value", value=_text_value(s),
                               quote=_window(s, m.span()))
        return None

    def _f_benefits(self, sents):
        s, m = _find(sents, r"優惠|回饋|專屬|折扣|推薦|權益|紅利", r"優惠|回饋|專屬|折扣|推薦|紅利")
        if s:
            return FieldAnswer("benefits", "value", value=_text_value(s), quote=_window(s, m.span()))
        return None

    # ---------- 會員 ----------

    def _f_auto_renew(self, sents):
        s, m = _find(sents, r"續約|續訂|續卡|展延|扣款", r"(?:不會|不)\s*自動(?:續約|續訂|續卡|展延|扣款)")
        if s:
            return FieldAnswer("auto_renew", "no", quote=_window(s, m.span()))
        s, m = _find(sents, r"續約|續訂|續卡|展延|扣款", r"自動(?:續約|續訂|續卡|展延|扣款)")
        if s:
            return FieldAnswer("auto_renew", "yes", quote=_window(s, m.span()))
        return None

    def _f_termination(self, sents):
        s, m = _find(sents, r"終止|停權|停用|刪除|暫停", r"(?:終止|停權|停用|刪除|暫停)[^。；]{0,20}(?:帳號|會員|服務|資格)")
        if s:
            return FieldAnswer("termination", "value", value=_text_value(s), quote=_window(s, m.span()))
        return None

    def _f_dispute(self, sents):
        s, m = _find(sents, r"管轄|仲裁|調解|準據法|爭議", r"[一-鿿]{2,8}地方法院|仲裁|調解|準據法")
        if s:
            return FieldAnswer("dispute", "value", value=_text_value(s), quote=_window(s, m.span()))
        return None


_OPTIONAL_TEXT = re.compile(
    r"選擇性|非必要|非必填|選填|可不勾選?|得不勾選|不勾選?亦可|不影響[^。]{0,10}(?:申請|服務|購買|使用|交易|權益)|自由選擇|自行決定"
)
_REQUIRED_TEXT = re.compile(r"必要|必須|必填|必選|須同意|需同意|始得|才能|方可|始可|方能|否則無法|否則將無法")
# 行銷、訂閱類的勾選通常可以不勾（只作為推測）
_MARKETING_TEXT = re.compile(r"電子報|訂閱|優惠(?:訊息|資訊|通知)|行銷|廣告|推播|活動(?:訊息|資訊)|願意(?:收到|接收)|我想(?:收到|接收)|共同行銷")


def detect_requirement(consent_text: str, dom_required: bool | None, signals: dict | None = None) -> tuple[str, str, bool]:
    """判斷一個勾選是「必要同意」還是「選擇性同意」。

    回傳 (requirement, 理由, 是否為推測)。依可靠程度由高到低檢查：
    1. 勾選文字明寫（選擇性／必須同意）
    2. 網頁行為：設為必填、勾選後「下一步」才能按、只有「我同意」按鈕才能繼續
    3. 網頁提供「我不同意」選項
    4. 推測：行銷、訂閱類的勾選
    文件內容的推測（條款寫明可拒絕、服務條款通常必要）在 API 層處理，因為要先分析完文件。
    """
    t = consent_text or ""
    signals = signals or {}
    if _OPTIONAL_TEXT.search(t):
        return "optional", "勾選文字說明為選擇性同意", False
    if _REQUIRED_TEXT.search(t) or re.match(r"^\s*[*＊]", t):
        return "required", "勾選文字說明須同意才能繼續", False
    if dom_required or signals.get("required"):
        return "required", "網頁將此勾選設為必填", False
    if signals.get("unlocks_submit"):
        return "required", "勾選之前，網頁的送出按鈕無法按", False
    if signals.get("gate_button"):
        return "required", "這個畫面只有「我同意」按鈕可以繼續", False
    if signals.get("has_decline_option"):
        return "optional", "網頁提供「我不同意」的選項", False
    if _MARKETING_TEXT.search(t):
        return "optional", "行銷、訂閱類的同意通常可以不勾", True
    return "unknown", "網頁沒有說明是否可以不勾", False


def infer_requirement_from_documents(documents: list[dict]) -> tuple[str, str, bool] | None:
    """勾選文字和網頁都沒說明時，從條款內容推測。"""
    fields = [f for d in documents for f in d.get("fields", [])]
    if any(f["key"] == "can_refuse" and f["status"] == "yes" for f in fields):
        return "optional", "條款寫明不同意不影響主要服務", False
    if any(f["key"] == "can_refuse" and f["status"] == "no" for f in fields):
        return "required", "條款寫明須同意才能使用服務", False
    types = {d.get("doc_type") for d in documents if d.get("doc_type")}
    if types and types <= {"joint_marketing"}:
        return "optional", "共同行銷的同意通常可以不勾", True
    if types and types & {"transaction", "membership", "privacy"} and "joint_marketing" not in types:
        return "required", "服務條款、交易條款或個資告知通常是使用服務的前提", True
    return None
