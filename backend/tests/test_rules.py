"""規則式分析的個別欄位測試：包含應該抓到的寫法，也包含不應誤判的寫法。"""
import pytest

from app.analyzers.rules import RuleAnalyzer
from app.classifier import classify
from app.text_utils import normalize, sentences

RULES = RuleAnalyzer()


def run(field: str, text: str):
    return getattr(RULES, f"_f_{field}")(sentences(normalize(text)))


@pytest.mark.parametrize("text, word", [
    ("因主辦單位取消演出者，全額退還票款。", "取消演出"),
    ("如因本中心停辦課程，全額退還已繳費用。", "停辦課程"),
    ("因航班取消或延誤超過4小時者，旅客得申請全額退款。", "航班取消"),
    ("遇颱風停駛時，免收退票手續費。", "颱風"),
])
def test_cancel_exceptions_found(text, word):
    ans = run("cancel_exceptions", text)
    assert ans and ans.status == "value" and word in ans.value


@pytest.mark.parametrize("text", [
    "訂單取消後，款項將於14個工作天內全額退還。",   # 消費者自己取消，不是例外
    "取消訂單須於出貨前提出。",
])
def test_cancel_exceptions_ignores_customer_cancellation(text):
    assert run("cancel_exceptions", text) is None


@pytest.mark.parametrize("text", [
    "我們的伺服器位於日本。",
    "您的資料儲存於位於新加坡及美國的資料中心。",
    "個人資料將傳輸至歐盟境內之合作廠商。",
    "資料可能傳輸至境外。",
])
def test_cross_border_yes(text):
    ans = run("cross_border", text)
    assert ans and ans.status == "yes"


@pytest.mark.parametrize("text", [
    "您的資料僅儲存於本診所位於臺北市的伺服器，不會傳輸至境外。",
    "我們不會將您的資料傳輸至美國或其他國家。",
])
def test_cross_border_no(text):
    ans = run("cross_border", text)
    assert ans and ans.status == "no"


@pytest.mark.parametrize("text", [
    "本公司伺服器位於臺北市。",
    "本公司為日本商示範股份有限公司在臺分公司。",   # 提到國家，但不是資料存放地
])
def test_cross_border_not_mentioned(text):
    assert run("cross_border", text) is None


def test_data_collected_includes_medical_records():
    ans = run("data_collected", "本診所蒐集您的姓名、身分證字號及病歷資料。")
    assert ans and "病歷" in ans.value


def test_classifier_recognizes_refund_policy_using_tuifei():
    text = normalize("學員得於開課日前申請退費，退還已繳費用之90%。開課後逾全期三分之一者，不予退費。")
    assert classify("示範補習班退費辦法", text) == "transaction"
