package tw.consent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import tw.consent.analysis.Classifier;
import tw.consent.analysis.FieldAnswer;
import tw.consent.analysis.RuleAnalyzer;
import tw.consent.text.TextUtils;

/** 規則式分析的個別欄位測試：包含應該抓到的寫法，也包含不應誤判的寫法。（對應 tests/test_rules.py） */
class RulesTest {

    static final RuleAnalyzer RULES = new RuleAnalyzer();

    static FieldAnswer run(String field, String text) {
        return RULES.analyzeField(field, TextUtils.sentences(TextUtils.normalize(text)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "因主辦單位取消演出者，全額退還票款。|取消演出",
            "如因本中心停辦課程，全額退還已繳費用。|停辦課程",
            "因航班取消或延誤超過4小時者，旅客得申請全額退款。|航班取消",
            "遇颱風停駛時，免收退票手續費。|颱風"})
    void cancelExceptionsFound(String text, String word) {
        FieldAnswer ans = run("cancel_exceptions", text);
        assertNotNull(ans);
        assertEquals("value", ans.status());
        assertTrue(ans.value().contains(word));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "訂單取消後，款項將於14個工作天內全額退還。", // 消費者自己取消，不是例外
            "取消訂單須於出貨前提出。"})
    void cancelExceptionsIgnoresCustomerCancellation(String text) {
        assertNull(run("cancel_exceptions", text));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "我們的伺服器位於日本。",
            "您的資料儲存於位於新加坡及美國的資料中心。",
            "個人資料將傳輸至歐盟境內之合作廠商。",
            "資料可能傳輸至境外。"})
    void crossBorderYes(String text) {
        FieldAnswer ans = run("cross_border", text);
        assertNotNull(ans);
        assertEquals("yes", ans.status());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "您的資料僅儲存於本診所位於臺北市的伺服器，不會傳輸至境外。",
            "我們不會將您的資料傳輸至美國或其他國家。"})
    void crossBorderNo(String text) {
        FieldAnswer ans = run("cross_border", text);
        assertNotNull(ans);
        assertEquals("no", ans.status());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "本公司伺服器位於臺北市。",
            "本公司為日本商示範股份有限公司在臺分公司。"}) // 提到國家，但不是資料存放地
    void crossBorderNotMentioned(String text) {
        assertNull(run("cross_border", text));
    }

    @Test
    void dataCollectedIncludesMedicalRecords() {
        FieldAnswer ans = run("data_collected", "本診所蒐集您的姓名、身分證字號及病歷資料。");
        assertNotNull(ans);
        assertTrue(ans.value().contains("病歷"));
    }

    @Test
    void classifierRecognizesRefundPolicyUsingTuifei() {
        String text = TextUtils.normalize("學員得於開課日前申請退費，退還已繳費用之90%。開課後逾全期三分之一者，不予退費。");
        assertEquals("transaction", Classifier.classify("示範補習班退費辦法", text));
    }
}
