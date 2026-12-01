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
    assert "文件分類正確：11/11" in out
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
