package tw.consent.analysis;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 判斷一個勾選是「必要同意」還是「選擇性同意」。 */
public final class RequirementDetector {

    private RequirementDetector() {}

    /**
     * @param requirement required / optional / unknown
     * @param reason      判斷理由（顯示在卡片上）
     * @param inferred    是否只是推測
     */
    public record Requirement(String requirement, String reason, boolean inferred) {}

    private static final Pattern OPTIONAL_TEXT = Pattern.compile(
            "選擇性|非必要|非必填|選填|可不勾選?|得不勾選|不勾選?亦可|不影響[^。]{0,10}(?:申請|服務|購買|使用|交易|權益)|自由選擇|自行決定");
    private static final Pattern REQUIRED_TEXT = Pattern.compile(
            "必要|必須|必填|必選|須同意|需同意|始得|才能|方可|始可|方能|否則無法|否則將無法");
    private static final Pattern STAR_PREFIX = Pattern.compile("^\\s*[*＊]");
    // 行銷、訂閱類的勾選通常可以不勾（只作為推測）
    private static final Pattern MARKETING_TEXT = Pattern.compile(
            "電子報|訂閱|優惠(?:訊息|資訊|通知)|行銷|廣告|推播|活動(?:訊息|資訊)|願意(?:收到|接收)|我想(?:收到|接收)|共同行銷");

    /**
     * 依可靠程度由高到低檢查：
     * <ol>
     *   <li>勾選文字明寫（選擇性／必須同意）</li>
     *   <li>網頁行為：設為必填、勾選後「下一步」才能按、只有「我同意」按鈕才能繼續</li>
     *   <li>網頁提供「我不同意」選項</li>
     *   <li>推測：行銷、訂閱類的勾選</li>
     * </ol>
     * 文件內容的推測在 {@link #inferFromDocuments} 處理，因為要先分析完文件。
     */
    public static Requirement detect(String consentText, Boolean domRequired, Map<String, Boolean> signals) {
        String t = consentText == null ? "" : consentText;
        Map<String, Boolean> s = signals == null ? Map.of() : signals;
        if (OPTIONAL_TEXT.matcher(t).find()) {
            return new Requirement("optional", "勾選文字說明為選擇性同意", false);
        }
        if (REQUIRED_TEXT.matcher(t).find() || STAR_PREFIX.matcher(t).find()) {
            return new Requirement("required", "勾選文字說明須同意才能繼續", false);
        }
        if (Boolean.TRUE.equals(domRequired) || is(s, "required")) {
            return new Requirement("required", "網頁將此勾選設為必填", false);
        }
        if (is(s, "unlocks_submit")) {
            return new Requirement("required", "勾選之前，網頁的送出按鈕無法按", false);
        }
        if (is(s, "gate_button")) {
            return new Requirement("required", "這個畫面只有「我同意」按鈕可以繼續", false);
        }
        if (is(s, "has_decline_option")) {
            return new Requirement("optional", "網頁提供「我不同意」的選項", false);
        }
        if (MARKETING_TEXT.matcher(t).find()) {
            return new Requirement("optional", "行銷、訂閱類的同意通常可以不勾", true);
        }
        return new Requirement("unknown", "網頁沒有說明是否可以不勾", false);
    }

    private static boolean is(Map<String, Boolean> signals, String key) {
        return Boolean.TRUE.equals(signals.get(key));
    }

    /** 勾選文字和網頁都沒說明時，從條款內容推測；無法推測時回傳 null。 */
    @SuppressWarnings("unchecked")
    public static Requirement inferFromDocuments(List<Map<String, Object>> documents) {
        boolean refuseYes = false;
        boolean refuseNo = false;
        Set<String> types = new HashSet<>();
        for (Map<String, Object> d : documents) {
            Object docType = d.get("doc_type");
            if (docType instanceof String type && !type.isEmpty()) {
                types.add(type);
            }
            Object fields = d.get("fields");
            if (fields instanceof List<?> list) {
                for (Object o : list) {
                    Map<String, Object> f = (Map<String, Object>) o;
                    if ("can_refuse".equals(f.get("key"))) {
                        refuseYes |= FieldAnswer.YES.equals(f.get("status"));
                        refuseNo |= FieldAnswer.NO.equals(f.get("status"));
                    }
                }
            }
        }
        if (refuseYes) {
            return new Requirement("optional", "條款寫明不同意不影響主要服務", false);
        }
        if (refuseNo) {
            return new Requirement("required", "條款寫明須同意才能使用服務", false);
        }
        if (!types.isEmpty() && types.equals(Set.of("joint_marketing"))) {
            return new Requirement("optional", "共同行銷的同意通常可以不勾", true);
        }
        if (!types.contains("joint_marketing")
                && (types.contains("transaction") || types.contains("membership") || types.contains("privacy"))) {
            return new Requirement("required", "服務條款、交易條款或個資告知通常是使用服務的前提", true);
        }
        return null;
    }
}
