package tw.consent.analysis;

/**
 * 一個檢查欄位：十秒卡片要回答的一個問題。
 *
 * @param kind yesno：回答是／否；value：一個值（金額、期限）；text：一段簡短描述；list：名單
 * @param numeric 數字欄位會額外用規則交叉比對
 */
public record FieldSpec(String key, String label, String question, String kind, boolean numeric) {

    public FieldSpec(String key, String label, String question, String kind) {
        this(key, label, question, kind, false);
    }
}
