package tw.consent.analysis;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tw.consent.text.TextUtils;

/**
 * 文件分類（DFD 2.2）：用關鍵字計分決定條款類型。
 * 標題的權重比內文高；分類是確定性的，同一份條款每次結果都一樣。
 */
public final class Classifier {

    private Classifier() {}

    private record Keyword(String word, int weight) {}

    private static final Map<String, List<Keyword>> TYPE_KEYWORDS = new LinkedHashMap<>();

    static {
        TYPE_KEYWORDS.put("joint_marketing", List.of(
                new Keyword("共同行銷", 6), new Keyword("交互運用", 5), new Keyword("共享成員", 5),
                new Keyword("子公司間", 3), new Keyword("行銷資料", 4), new Keyword("關係企業", 2),
                new Keyword("行銷", 1)));
        TYPE_KEYWORDS.put("transaction", List.of(
                new Keyword("退票", 4), new Keyword("退款", 3), new Keyword("退貨", 3), new Keyword("退費", 3),
                new Keyword("取消", 2), new Keyword("購票", 3), new Keyword("訂票", 3), new Keyword("手續費", 2),
                new Keyword("改票", 3), new Keyword("交易", 1)));
        TYPE_KEYWORDS.put("privacy", List.of(
                new Keyword("個人資料", 3), new Keyword("隱私", 4), new Keyword("個資", 3), new Keyword("蒐集", 2),
                new Keyword("Cookie", 2), new Keyword("特定目的", 2)));
        TYPE_KEYWORDS.put("membership", List.of(
                new Keyword("會員條款", 5), new Keyword("服務條款", 4), new Keyword("使用條款", 4),
                new Keyword("會員", 2), new Keyword("帳號", 2), new Keyword("自動續約", 3), new Keyword("停權", 2)));
    }

    /** 分數相同時的優先順序：共同行銷條款常也寫到「個人資料」，所以排在前面 */
    private static final List<String> PRIORITY = List.of("joint_marketing", "transaction", "privacy", "membership");

    private static int count(String text, String word) {
        int n = 0;
        int from = 0;
        while ((from = text.indexOf(word, from)) >= 0) {
            n++;
            from += word.length();
        }
        return n;
    }

    private static int score(String docType, String text, int weight) {
        int s = 0;
        for (Keyword k : TYPE_KEYWORDS.get(docType)) {
            s += Math.min(count(text, k.word()), 5) * k.weight() * weight;
        }
        return s;
    }

    public static String classify(String title, String text) {
        String t = title == null ? "" : title;
        String body = text == null ? "" : text;
        body = TextUtils.truncate(body, 4000);
        String best = null;
        int bestScore = -1;
        for (String type : PRIORITY) {
            int total = score(type, t, 4) + score(type, body, 1);
            if (total > bestScore) { // 分數相同時保留排在前面的類型
                best = type;
                bestScore = total;
            }
        }
        return bestScore == 0 ? "membership" : best;
    }
}
