package tw.consent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import tw.consent.analysis.ClaudeAnalyzerAccess;
import tw.consent.analysis.FieldAnswer;
import tw.consent.analysis.FieldSpec;
import tw.consent.analysis.RequirementDetector;
import tw.consent.analysis.RequirementDetector.Requirement;
import tw.consent.analysis.Verifier;
import tw.consent.analysis.Verifier.Verified;
import tw.consent.config.AppSettings;
import tw.consent.text.TextUtils;
import tw.consent.text.TextUtils.Span;
import tw.consent.tools.Evaluate;

/** 對應 Python 版 tests/test_text_and_verify.py */
class TextAndVerifyTest {

    static final String TEXT = TextUtils.normalize("辦理退票時，每張車票酌收手續費新臺幣20元。\n列車出發前30分鐘內，恕不受理退票。");
    static final FieldSpec FEE = new FieldSpec("cancel_fee", "手續費", "", "value", true);

    static FieldAnswer value(String key, String value, String quote) {
        return new FieldAnswer(key, "value", value, quote);
    }

    static FieldAnswer value(String value) {
        return new FieldAnswer("cancel_fee", "value", value, null);
    }

    @Test
    void normalizeDropsInvisibleCharacters() {
        // 國泰航空條款頁的原始碼在句子中間夾帶 NUL；複製貼上的版本沒有
        String fromPage = TextUtils.normalize("將不可只就兩人\u0000\u0000中的一人\u200b之航班機票完成付款。");
        assertEquals("將不可只就兩人中的一人之航班機票完成付款。", fromPage);
        assertEquals(TextUtils.normalize("第一行\n第二行"), TextUtils.normalize("第一行\n\ufeff第二行"));
    }

    @Test
    void normalizeIgnoresVolatileDatesAndSpacing() {
        String a = TextUtils.normalize("最後更新日期：2026年1月1日\n第一條　本條款   適用於會員。");
        String b = TextUtils.normalize("最後更新日期：2026年9月9日\n\n第一條 本條款 適用於會員。");
        assertEquals(a, b);
        assertEquals(TextUtils.contentHash(a), TextUtils.contentHash(b));
    }

    @Test
    void locateIgnoresWhitespaceAndFullwidth() {
        Span s = TextUtils.locate("每張車票酌收手續費 新臺幣20元", TEXT);
        assertEquals("每張車票酌收手續費新臺幣20元", TEXT.substring(s.start(), s.end()).replace(" ", ""));
    }

    @Test
    void verifyAcceptsGroundedAnswer() {
        Verified v = Verifier.verify(value("cancel_fee", "新臺幣20元", "每張車票酌收手續費新臺幣20元"), FEE, TEXT, 80);
        assertEquals("value", v.answer().status());
        assertNotNull(v.quoteStart());
    }

    @Test
    void verifyRejectsQuoteNotInText() {
        Verified v = Verifier.verify(value("cancel_fee", "新臺幣20元", "每張收取手續費二十元"), FEE, TEXT, 80);
        assertEquals("undetermined", v.answer().status());
        assertTrue(v.answer().note().contains("引文"));
    }

    @Test
    void verifyRejectsFabricatedNumber() {
        // 引文是真的，但答案裡的 25 元是捏造的
        Verified v = Verifier.verify(value("cancel_fee", "新臺幣25元", "每張車票酌收手續費新臺幣20元"), FEE, TEXT, 80);
        assertEquals("undetermined", v.answer().status());
        assertTrue(v.answer().note().contains("25"));
    }

    @Test
    void verifyRejectsDisagreementWithRules() {
        FieldAnswer rule = value("新臺幣20元");
        // 引文與數字都對得上「30」，但規則抓到的手續費是 20 元
        Verified v = Verifier.verify(value("cancel_fee", "30分鐘", "列車出發前30分鐘內"), FEE, TEXT, 80, rule);
        assertEquals("undetermined", v.answer().status());
    }

    @Test
    void storedQuoteIsShortAndExact() {
        String longText = TextUtils.normalize("甲".repeat(200));
        Verified v = Verifier.verify(FieldAnswer.yes("k", "甲".repeat(150)), new FieldSpec("k", "", "", "yesno"),
                longText, 80);
        assertEquals(80, v.answer().quote().length());
        assertEquals(0, v.quoteStart());
    }

    @Test
    void consensusMarksDisagreementUndetermined() {
        List<FieldSpec> fields = List.of(FEE);
        assertEquals("value", Verifier.consensus(List.of(List.of(value("20元")), List.of(value("20 元"))), fields)
                .get(0).status());
        assertEquals("undetermined", Verifier.consensus(List.of(List.of(value("20元")), List.of(value("30元"))), fields)
                .get(0).status());
    }

    @Test
    void goldsetRegression() throws Exception {
        // 測試集的錯誤率不能變高：寧可回答「無法判斷」，也不要顯示錯的答案。
        Evaluate.Report report = Evaluate.run(null, new AppSettings(), 0.8);
        assertEquals(report.documentCount(), report.classifiedCorrect(), "文件分類有錯：\n" + report.text());
        assertTrue(report.wrongPercent() <= 5, report.text());
    }

    @Test
    void parseAiResponseIsDefensive() {
        List<FieldSpec> fields = List.of(FEE, new FieldSpec("can_cancel", "可否取消", "", "yesno"),
                new FieldSpec("partners", "對象", "", "list"));
        String raw = "以下是結果：{\"fields\": [{\"key\": \"cancel_fee\", \"status\": \"value\", \"value\": \"20元\", \"quote\": \"手續費20元\"},"
                + "{\"key\": \"can_cancel\", \"status\": \"maybe\"}, {\"key\": \"partners\", \"status\": \"value\", \"value\": [\"甲公司\", \"乙公司\"], \"quote\": \"x\"}]}";
        Map<String, FieldAnswer> out = ClaudeAnalyzerAccess.parseResponse(raw, fields).stream()
                .collect(Collectors.toMap(FieldAnswer::key, Function.identity()));
        assertEquals("20元", out.get("cancel_fee").value());
        assertEquals("undetermined", out.get("can_cancel").status()); // 不在允許清單的狀態一律視為無法判斷
        assertEquals("甲公司、乙公司", out.get("partners").value());
        assertTrue(ClaudeAnalyzerAccess.parseResponse("{\"fields\": []}", fields).stream()
                .allMatch(a -> "undetermined".equals(a.status())));
    }

    // ---------- AI 答案的寬鬆比對（仍然必須是原文） ----------

    static final String PRIVACY = TextUtils.normalize(
            "本公司將蒐集您的姓名、電話及電子郵件。\n本公司僅將您的資料提供予委外廠商。\n您得隨時請求刪除您的個人資料。");
    static final FieldSpec DATA = new FieldSpec("data_collected", "蒐集的資料", "", "list");
    static final FieldSpec REFUSE = new FieldSpec("can_refuse", "可否拒絕", "", "yesno");

    @Test
    void quoteWithEllipsisIsAcceptedWhenEveryPieceIsInText() {
        Verified v = Verifier.verify(value("cancel_fee", "新臺幣20元", "「辦理退票時…手續費新臺幣20元」"), FEE, TEXT, 80);
        assertEquals("value", v.answer().status());
        assertEquals(0, v.quoteStart());
    }

    @Test
    void quoteWithEllipsisIsRejectedWhenAPieceIsMadeUp() {
        Verified v = Verifier.verify(value("cancel_fee", "新臺幣20元", "辦理退票時…手續費新臺幣20元整"), FEE, TEXT, 80);
        assertEquals("undetermined", v.answer().status());
    }

    @Test
    void consensusNumericFieldComparesNumbersNotWording() {
        assertEquals("value", Verifier.consensus(
                List.of(List.of(value("新臺幣20元")), List.of(value("每張20元"))), List.of(FEE)).get(0).status());
    }

    private static String consensusStatus(FieldAnswer a, FieldAnswer b, FieldSpec f, String text) {
        return Verifier.consensus(List.of(List.of(a), List.of(b)), List.of(f), text, null).get(0).status();
    }

    @Test
    void consensusTextFieldAgreesWhenQuotesPointToSamePassage() {
        assertEquals("value", consensusStatus(
                value("data_collected", "姓名、電話、電子郵件", "蒐集您的姓名、電話及電子郵件"),
                value("data_collected", "姓名、電話及電子郵件", "本公司將蒐集您的姓名"), DATA, PRIVACY));
    }

    @Test
    void consensusTextFieldDisagreesWhenQuotesAreDifferentPassages() {
        assertEquals("undetermined", consensusStatus(
                value("data_collected", "姓名、電話", "蒐集您的姓名、電話及電子郵件"),
                value("data_collected", "委外廠商", "提供予委外廠商"), DATA, PRIVACY));
    }

    @Test
    void consensusTextFieldAgreesWhenQuotesAreDifferentPartsOfSameSentence() {
        assertEquals("value", consensusStatus(
                value("data_collected", "姓名", "本公司將蒐集您的姓名"),
                value("data_collected", "電話、電子郵件", "電話及電子郵件"), DATA, PRIVACY));
    }

    @Test
    void consensusTakesGroundedAnswerWhenOtherRunMissedIt() {
        List<FieldAnswer> out = Verifier.consensus(List.of(
                List.of(value("data_collected", "姓名、電話", "蒐集您的姓名、電話及電子郵件")),
                List.of(new FieldAnswer("data_collected", "not_mentioned"))), List.of(DATA), PRIVACY, null);
        assertEquals("姓名、電話", out.get(0).value());
    }

    @Test
    void consensusYesNoMissedOnceStaysUndeterminedWithoutRuleSupport() {
        // 是／否題方向錯了代價很高：只有一次答「是」、另一次沒找到，又沒有規則印證，仍不回答
        assertEquals("undetermined", consensusStatus(FieldAnswer.yes("can_refuse", "您得隨時請求刪除"),
                new FieldAnswer("can_refuse", "not_mentioned"), REFUSE, PRIVACY));
    }

    @Test
    void consensusUsesRunThatRulesConfirm() {
        List<FieldAnswer> rule = List.of(value("cancel_fee", "新臺幣20元", "每張車票酌收手續費新臺幣20元"));
        List<FieldAnswer> out = Verifier.consensus(List.of(
                List.of(value("cancel_fee", "新臺幣20元", "每張車票酌收手續費新臺幣20元")),
                List.of(value("cancel_fee", "30分鐘", "列車出發前30分鐘內"))), List.of(FEE), TEXT, rule);
        assertEquals("value", out.get(0).status());
        assertTrue(out.get(0).value().contains("20"));
    }

    @Test
    void consensusOppositeYesNoAnswersStayUndeterminedWithoutRule() {
        assertEquals("undetermined", consensusStatus(FieldAnswer.yes("can_refuse", "您得隨時請求刪除"),
                FieldAnswer.no("can_refuse", "您得隨時請求刪除"), REFUSE, PRIVACY));
    }

    // ---------- 必要／選擇性同意的判斷 ----------

    @Test
    void requirementFromPageBehaviour() {
        String text = "我已閱讀並同意服務使用條款";
        assertEquals(new Requirement("unknown", "網頁沒有說明是否可以不勾", false),
                RequirementDetector.detect(text, null, null));
        assertEquals("required", RequirementDetector.detect(text, null, Map.of("unlocks_submit", true)).requirement());
        assertEquals("required", RequirementDetector.detect(text, null, Map.of("gate_button", true)).requirement());
        assertEquals("required", RequirementDetector.detect(text, null, Map.of("required", true)).requirement());
        assertEquals("optional", RequirementDetector.detect("我同意 共同行銷條款", null,
                Map.of("has_decline_option", true)).requirement());
    }

    @Test
    void requirementTextBeatsPageBehaviour() {
        // 勾選文字明寫「選擇性」時，以文字為準
        assertEquals("optional", RequirementDetector.detect("（選擇性）我同意接收優惠訊息", null,
                Map.of("unlocks_submit", true)).requirement());
        assertEquals("required", RequirementDetector.detect("＊我已閱讀並同意會員條款", null, null).requirement());
    }

    @Test
    void marketingOptInIsInferredOptional() {
        Requirement r = RequirementDetector.detect("我願意收到電子報與優惠訊息", null, null);
        assertEquals("optional", r.requirement());
        assertTrue(r.inferred());
    }

    @Test
    void requirementInferredFromDocumentTypes() {
        assertEquals(new Requirement("required", "服務條款、交易條款或個資告知通常是使用服務的前提", true),
                RequirementDetector.inferFromDocuments(List.of(Map.of("doc_type", "membership", "fields", List.of()))));
        assertEquals("optional", RequirementDetector.inferFromDocuments(
                List.of(Map.of("doc_type", "joint_marketing", "fields", List.of()))).requirement());
        Requirement refuseYes = RequirementDetector.inferFromDocuments(List.of(Map.of("doc_type", "joint_marketing",
                "fields", List.of(Map.of("key", "can_refuse", "status", "yes")))));
        assertFalse(refuseYes.inferred());
        assertNull(RequirementDetector.inferFromDocuments(List.of()));
    }
}
