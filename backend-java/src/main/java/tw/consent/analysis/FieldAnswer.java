package tw.consent.analysis;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 一個欄位的判斷結果。
 *
 * @param status yes / no / value / not_mentioned / undetermined
 * @param quote  原文引文（status 為 yes、no、value 時必須有）
 * @param note   被判定為「無法判斷」時的原因，給管理員看
 * @param extra  額外資訊，例如分享對象的家數
 */
public record FieldAnswer(String key, String status, String value, String quote, String note,
                          Map<String, Object> extra) {

    // 判斷狀態（也是資料表 analysis_results.status 存的值）
    public static final String YES = "yes";
    public static final String NO = "no";
    public static final String VALUE = "value";
    public static final String NOT_MENTIONED = "not_mentioned";
    public static final String UNDETERMINED = "undetermined";

    public static final Set<String> STATUSES = Set.of(YES, NO, VALUE, NOT_MENTIONED, UNDETERMINED);
    /** 有答案、而且必須有原文引文的狀態 */
    public static final Set<String> GROUNDED = Set.of(YES, NO, VALUE);

    public FieldAnswer {
        extra = extra == null ? Map.of() : extra;
    }

    public FieldAnswer(String key, String status) {
        this(key, status, null, null, null, null);
    }

    public FieldAnswer(String key, String status, String value, String quote) {
        this(key, status, value, quote, null, null);
    }

    public static FieldAnswer yes(String key, String quote) {
        return new FieldAnswer(key, YES, null, quote);
    }

    public static FieldAnswer no(String key, String quote) {
        return new FieldAnswer(key, NO, null, quote);
    }

    public static FieldAnswer value(String key, String value, String quote) {
        return new FieldAnswer(key, VALUE, value, quote);
    }

    public static FieldAnswer undetermined(String key, String note) {
        return new FieldAnswer(key, UNDETERMINED, null, null, note, null);
    }

    public boolean isGrounded() {
        return GROUNDED.contains(status);
    }

    /** 兩個答案是否完全相同（值忽略空白差異）。 */
    public boolean sameAnswer(FieldAnswer other) {
        if (!Objects.equals(status, other.status)) {
            return false;
        }
        if (VALUE.equals(status)) {
            return stripSpaces(value).equals(stripSpaces(other.value));
        }
        return true;
    }

    private static String stripSpaces(String v) {
        return v == null ? "" : v.replaceAll("(?U)\\s+", "");
    }
}
