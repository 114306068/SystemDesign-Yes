from app.analyzers.base import FieldAnswer, FieldSpec
from app.text_utils import content_hash, locate, normalize
from app.verifier import consensus, verify

TEXT = normalize("辦理退票時，每張車票酌收手續費新臺幣20元。\n列車出發前30分鐘內，恕不受理退票。")
FEE = FieldSpec("cancel_fee", "手續費", "", "value", numeric=True)


def test_normalize_ignores_volatile_dates_and_spacing():
    a = normalize("最後更新日期：2026年1月1日\n第一條　本條款   適用於會員。")
    b = normalize("最後更新日期：2026年9月9日\n\n第一條 本條款 適用於會員。")
    assert a == b
    assert content_hash(a) == content_hash(b)


def test_locate_ignores_whitespace_and_fullwidth():
    start, end = locate("每張車票酌收手續費 新臺幣20元", TEXT)
    assert TEXT[start:end].replace(" ", "") == "每張車票酌收手續費新臺幣20元"


def test_verify_accepts_grounded_answer():
    ans, start = verify(FieldAnswer("cancel_fee", "value", "新臺幣20元", "每張車票酌收手續費新臺幣20元"), FEE, TEXT, 80)
    assert ans.status == "value" and start is not None


def test_verify_rejects_quote_not_in_text():
    ans, _ = verify(FieldAnswer("cancel_fee", "value", "新臺幣20元", "每張收取手續費二十元"), FEE, TEXT, 80)
    assert ans.status == "undetermined"
    assert "引文" in ans.note


def test_verify_rejects_fabricated_number():
    # 引文是真的，但答案裡的 25 元是捏造的
    ans, _ = verify(FieldAnswer("cancel_fee", "value", "新臺幣25元", "每張車票酌收手續費新臺幣20元"), FEE, TEXT, 80)
    assert ans.status == "undetermined"
    assert "25" in ans.note


def test_verify_rejects_disagreement_with_rules():
    rule = FieldAnswer("cancel_fee", "value", "新臺幣20元")
    # 引文與數字都對得上「30」，但規則抓到的手續費是 20 元
    ans, _ = verify(FieldAnswer("cancel_fee", "value", "30分鐘", "列車出發前30分鐘內"), FEE, TEXT, 80, rule_answer=rule)
    assert ans.status == "undetermined"


def test_stored_quote_is_short_and_exact():
    long_text = normalize("甲" * 200)
    ans, start = verify(FieldAnswer("k", "yes", quote="甲" * 150), FieldSpec("k", "", "", "yesno"), long_text, 80)
    assert len(ans.quote) == 80 and start == 0


def test_consensus_marks_disagreement_undetermined():
    fields = [FEE]
    agreed = consensus([[FieldAnswer("cancel_fee", "value", "20元")], [FieldAnswer("cancel_fee", "value", "20 元")]], fields)
    assert agreed[0].status == "value"
    split = consensus([[FieldAnswer("cancel_fee", "value", "20元")], [FieldAnswer("cancel_fee", "value", "30元")]], fields)
    assert split[0].status == "undetermined"


def test_goldset_regression():
    """測試集的錯誤率不能變高：寧可回答「無法判斷」，也不要顯示錯的答案。"""
    import subprocess
    import sys
    from pathlib import Path

    root = Path(__file__).resolve().parent.parent
    out = subprocess.run([sys.executable, str(root / "scripts" / "evaluate.py")], capture_output=True, text=True,
                         cwd=root, check=True).stdout
    classified = out.split("文件分類正確：")[1].split("\n")[0]
    correct, total = classified.split("/")
    assert correct == total, f"文件分類有錯：{classified}"
    wrong_rate = int(out.split("顯示了答案但答案錯誤的比例：")[1].split("%")[0])
    assert wrong_rate <= 5


def test_parse_ai_response_is_defensive():
    from app.analyzers.llm import parse_response

    fields = [FEE, FieldSpec("can_cancel", "可否取消", "", "yesno"), FieldSpec("partners", "對象", "", "list")]
    raw = '以下是結果：{"fields": [{"key": "cancel_fee", "status": "value", "value": "20元", "quote": "手續費20元"},' \
          '{"key": "can_cancel", "status": "maybe"}, {"key": "partners", "status": "value", "value": ["甲公司", "乙公司"], "quote": "x"}]}'
    out = {a.key: a for a in parse_response(raw, fields)}
    assert out["cancel_fee"].value == "20元"
    assert out["can_cancel"].status == "undetermined"  # 不在允許清單的狀態一律視為無法判斷
    assert out["partners"].value == "甲公司、乙公司"
    missing = parse_response('{"fields": []}', fields)
    assert all(a.status == "undetermined" for a in missing)


# ---------- AI 答案的寬鬆比對（仍然必須是原文） ----------

PRIVACY = normalize("本公司將蒐集您的姓名、電話及電子郵件。\n本公司僅將您的資料提供予委外廠商。\n您得隨時請求刪除您的個人資料。")
DATA = FieldSpec("data_collected", "蒐集的資料", "", "list")


def test_quote_with_ellipsis_is_accepted_when_every_piece_is_in_text():
    ans, start = verify(FieldAnswer("cancel_fee", "value", "新臺幣20元", quote="「辦理退票時…手續費新臺幣20元」"), FEE, TEXT, 80)
    assert ans.status == "value" and start == 0


def test_quote_with_ellipsis_is_rejected_when_a_piece_is_made_up():
    ans, _ = verify(FieldAnswer("cancel_fee", "value", "新臺幣20元", quote="辦理退票時…手續費新臺幣20元整"), FEE, TEXT, 80)
    assert ans.status == "undetermined"


def test_consensus_numeric_field_compares_numbers_not_wording():
    agreed = consensus([[FieldAnswer("cancel_fee", "value", "新臺幣20元")], [FieldAnswer("cancel_fee", "value", "每張20元")]], [FEE])
    assert agreed[0].status == "value"


def test_consensus_text_field_agrees_when_quotes_point_to_same_passage():
    runs = [
        [FieldAnswer("data_collected", "value", "姓名、電話、電子郵件", quote="蒐集您的姓名、電話及電子郵件")],
        [FieldAnswer("data_collected", "value", "姓名、電話及電子郵件", quote="本公司將蒐集您的姓名")],
    ]
    assert consensus(runs, [DATA], PRIVACY)[0].status == "value"


def test_consensus_text_field_disagrees_when_quotes_are_different_passages():
    runs = [
        [FieldAnswer("data_collected", "value", "姓名、電話", quote="蒐集您的姓名、電話及電子郵件")],
        [FieldAnswer("data_collected", "value", "委外廠商", quote="提供予委外廠商")],
    ]
    assert consensus(runs, [DATA], PRIVACY)[0].status == "undetermined"


def test_consensus_text_field_agrees_when_quotes_are_different_parts_of_same_sentence():
    runs = [
        [FieldAnswer("data_collected", "value", "姓名", quote="本公司將蒐集您的姓名")],
        [FieldAnswer("data_collected", "value", "電話、電子郵件", quote="電話及電子郵件")],
    ]
    assert consensus(runs, [DATA], PRIVACY)[0].status == "value"


def test_consensus_takes_grounded_answer_when_other_run_missed_it():
    runs = [
        [FieldAnswer("data_collected", "value", "姓名、電話", quote="蒐集您的姓名、電話及電子郵件")],
        [FieldAnswer("data_collected", "not_mentioned")],
    ]
    assert consensus(runs, [DATA], PRIVACY)[0].value == "姓名、電話"


REFUSE = FieldSpec("can_refuse", "可否拒絕", "", "yesno")


def test_consensus_yesno_missed_once_stays_undetermined_without_rule_support():
    # 是／否題方向錯了代價很高：只有一次答「是」、另一次沒找到，又沒有規則印證，仍不回答
    runs = [[FieldAnswer("can_refuse", "yes", quote="您得隨時請求刪除")], [FieldAnswer("can_refuse", "not_mentioned")]]
    assert consensus(runs, [REFUSE], PRIVACY)[0].status == "undetermined"


def test_consensus_uses_run_that_rules_confirm():
    runs = [
        [FieldAnswer("cancel_fee", "value", "新臺幣20元", quote="每張車票酌收手續費新臺幣20元")],
        [FieldAnswer("cancel_fee", "value", "30分鐘", quote="列車出發前30分鐘內")],
    ]
    rule = [FieldAnswer("cancel_fee", "value", "新臺幣20元", quote="每張車票酌收手續費新臺幣20元")]
    agreed = consensus(runs, [FEE], TEXT, rule_answers=rule)
    assert agreed[0].status == "value" and "20" in agreed[0].value


def test_consensus_opposite_yesno_answers_stay_undetermined_without_rule():
    runs = [[FieldAnswer("can_refuse", "yes", quote="您得隨時請求刪除")], [FieldAnswer("can_refuse", "no", quote="您得隨時請求刪除")]]
    assert consensus(runs, [REFUSE], PRIVACY)[0].status == "undetermined"


# ---------- 必要／選擇性同意的判斷 ----------

from app.analyzers.rules import detect_requirement, infer_requirement_from_documents  # noqa: E402


def test_requirement_from_page_behaviour():
    text = "我已閱讀並同意服務使用條款"
    assert detect_requirement(text, None) == ("unknown", "網頁沒有說明是否可以不勾", False)
    assert detect_requirement(text, None, {"unlocks_submit": True})[0] == "required"
    assert detect_requirement(text, None, {"gate_button": True})[0] == "required"
    assert detect_requirement(text, None, {"required": True})[0] == "required"
    assert detect_requirement("我同意 共同行銷條款", None, {"has_decline_option": True})[0] == "optional"


def test_requirement_text_beats_page_behaviour():
    # 勾選文字明寫「選擇性」時，以文字為準
    assert detect_requirement("（選擇性）我同意接收優惠訊息", None, {"unlocks_submit": True})[0] == "optional"
    assert detect_requirement("＊我已閱讀並同意會員條款", None)[0] == "required"


def test_marketing_opt_in_is_inferred_optional():
    req, _, inferred = detect_requirement("我願意收到電子報與優惠訊息", None)
    assert req == "optional" and inferred


def test_requirement_inferred_from_document_types():
    assert infer_requirement_from_documents([{"doc_type": "membership", "fields": []}]) == (
        "required", "服務條款、交易條款或個資告知通常是使用服務的前提", True)
    assert infer_requirement_from_documents([{"doc_type": "joint_marketing", "fields": []}])[0] == "optional"
    refuse_yes = [{"doc_type": "joint_marketing", "fields": [{"key": "can_refuse", "status": "yes"}]}]
    assert infer_requirement_from_documents(refuse_yes)[2] is False
    assert infer_requirement_from_documents([]) is None
