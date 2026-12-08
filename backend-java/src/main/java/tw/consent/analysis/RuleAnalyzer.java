package tw.consent.analysis;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tw.consent.text.TextUtils;

/**
 * 規則式分析器。
 *
 * <p>兩個用途：
 * <ol>
 *   <li>沒有設定 AI 金鑰時，作為唯一的分析器（離線也能展示）。</li>
 *   <li>有 AI 時，用來交叉比對金額、期限等數字欄位。</li>
 * </ol>
 * 每個判斷都回傳一段原文引文，引文一定是原文的連續片段。
 */
public class RuleAnalyzer implements Analyzer {

    /** 分析器名稱（也記錄在 terms_versions.analyzer） */
    public static final String NAME = "rules";

    static final int QUOTE_LIMIT = 80;

    private static final String MONEY = "(?:新臺幣|新台幣|NT\\$)?\\s*\\d[\\d,]*\\s*元";
    private static final String PERCENT = "(?:百分之\\s*\\d+|\\d+(?:\\.\\d+)?\\s*%)";
    private static final String DURATION = "\\d+\\s*(?:分鐘|小時|個工作天|工作天|日|天|個月|年)";
    private static final String NEG = "(?:不得|不可|不能|恕不|不予|不受理|不接受|無法)";
    // 公司名稱前常見的非名稱字詞
    private static final Pattern PREFIX = Pattern.compile(
            "^(?:您同意|本人同意|同意|包括|包含|例如|如|為|及|與|和|暨|以及|提供予|提供給|由|將|下列|即|含|"
                    + "關係企業|子公司|共享成員|合作夥伴)+");
    private static final Pattern HEADING_END = Pattern.compile("[。；;!?！？]$");

    private final Map<String, Function<List<String>, FieldAnswer>> rules = Map.ofEntries(
            // 交易／退款
            Map.entry("can_cancel", this::canCancel),
            Map.entry("cancel_deadline", this::cancelDeadline),
            Map.entry("cancel_fee", this::cancelFee),
            Map.entry("cancel_exceptions", this::cancelExceptions),
            // 個資
            Map.entry("data_collected", this::dataCollected),
            Map.entry("shared_with", this::sharedWith),
            Map.entry("retention", this::retention),
            Map.entry("cross_border", this::crossBorder),
            // 共同行銷
            Map.entry("partners", this::partners),
            Map.entry("can_refuse", this::canRefuse),
            Map.entry("withdraw_method", this::withdrawMethod),
            Map.entry("benefits", this::benefits),
            // 會員
            Map.entry("auto_renew", this::autoRenew),
            Map.entry("termination", this::termination),
            Map.entry("dispute", this::dispute));

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<FieldAnswer> analyze(String text, String docType, String docTypeName, List<FieldSpec> fields) {
        List<String> sents = TextUtils.sentences(text);
        List<FieldAnswer> answers = new ArrayList<>();
        for (FieldSpec f : fields) {
            FieldAnswer ans = analyzeField(f.key(), sents);
            answers.add(ans != null ? ans : new FieldAnswer(f.key(), FieldAnswer.NOT_MENTIONED));
        }
        return answers;
    }

    /** 用規則判斷一個欄位；沒有對應規則或找不到時回傳 null。 */
    public FieldAnswer analyzeField(String key, List<String> sents) {
        Function<List<String>, FieldAnswer> rule = rules.get(key);
        return rule == null ? null : rule.apply(sents);
    }

    // ---------- 共用工具 ----------

    /** 回傳句子中包含 [start, end) 的片段，長度不超過 limit。 */
    static String window(String sentence, int start, int end) {
        int limit = QUOTE_LIMIT;
        if (sentence.length() <= limit) {
            return sentence;
        }
        int pad = Math.max(0, (limit - (end - start)) / 2);
        int lo = Math.max(0, start - pad);
        int hi = Math.min(sentence.length(), lo + limit);
        lo = Math.max(0, hi - limit);
        return sentence.substring(lo, hi);
    }

    private static String window(Hit hit) {
        return window(hit.sentence(), hit.match().start(), hit.match().end());
    }

    /** 標題（例如「四、國際傳輸」）不能當作判斷依據。 */
    static boolean isHeading(String s) {
        return s.length() <= 16 && !HEADING_END.matcher(s).find();
    }

    static String textValue(String s) {
        return s.length() <= 60 ? s : s.substring(0, 59) + "…";
    }

    /** 找到的句子與比對結果 */
    private record Hit(String sentence, Matcher match) {}

    private static Hit find(List<String> sents, String must, String pattern) {
        return find(sents, must, pattern, null);
    }

    /** 找第一個同時符合 must 與 pattern 的句子（略過標題）。 */
    private static Hit find(List<String> sents, String must, String pattern, String exclude) {
        Pattern mustRe = Pattern.compile(must);
        Pattern patRe = Pattern.compile(pattern);
        Pattern excludeRe = exclude == null ? null : Pattern.compile(exclude);
        for (String s : sents) {
            if (isHeading(s) || !mustRe.matcher(s).find()) {
                continue;
            }
            if (excludeRe != null && excludeRe.matcher(s).find()) {
                continue;
            }
            Matcher m = patRe.matcher(s);
            if (m.find()) {
                return new Hit(s, m);
            }
        }
        return null;
    }

    private static List<String> unique(List<String> items) {
        return new ArrayList<>(new LinkedHashSet<>(items));
    }

    // ---------- 交易／退款 ----------

    private FieldAnswer canCancel(List<String> sents) {
        Hit h = find(sents, "退票|退款|取消|退貨|退費",
                "(?:得|可|可以|受理|辦理|申請)[^。；]{0,10}(?:退票|退款|取消|退貨|退費)"
                        + "|(?:退票|退款|退貨|退費)[^。；]{0,6}(?:手續費|期限|方式)",
                NEG + ".{0,8}(?:退票|退款|取消|退貨|退費)");
        if (h != null) {
            return FieldAnswer.yes("can_cancel", window(h));
        }
        h = find(sents, "退票|退款|取消|退貨|退費", NEG + ".{0,8}(?:退票|退款|取消|退貨|退費)");
        if (h != null) {
            return FieldAnswer.no("can_cancel", window(h));
        }
        return null;
    }

    private FieldAnswer cancelDeadline(List<String> sents) {
        String pattern = "(?:出發|發車|開車|乘車|使用|入住|活動|演出|取貨|收到商品|到貨|交易)[^。；]{0,8}?"
                + "(?:前|後)\\s*" + DURATION + "|" + DURATION + "\\s*(?:前|內)";
        Hit h = find(sents, "退票|退款|取消|退貨|退費|解除", pattern);
        if (h != null) {
            return FieldAnswer.value("cancel_deadline", h.match().group().strip(), window(h));
        }
        return null;
    }

    private FieldAnswer cancelFee(List<String> sents) {
        Hit free = find(sents, "手續費|服務費|違約金", "(?:免收|免付|不收取?)[^。；]{0,4}(?:手續費|服務費)");
        Hit h = find(sents, "手續費|服務費|違約金", "(?:每[張筆件次人])?\\s*(?:" + MONEY + "|" + PERCENT + ")",
                "^[^。]*(?:颱風|天災|不可抗力)");
        if (h != null) {
            String value = h.match().group().replaceAll("\\s+", " ").strip();
            return FieldAnswer.value("cancel_fee", value, window(h));
        }
        if (free != null) {
            return FieldAnswer.value("cancel_fee", "免收", window(free));
        }
        return null;
    }

    // 業者端取消活動（「取消演出」「航班取消」「停辦課程」）；不含消費者自己「取消訂單」
    private static final String EVENT_CANCEL =
            "(?:取消|停辦|停止|延期)\\s*(?:演出|活動|課程|航班|班次|場次|表演|比賽)"
                    + "|(?:演出|活動|課程|航班|班次|場次|表演|比賽)\\s*(?:取消|停辦|延期)";

    private FieldAnswer cancelExceptions(List<String> sents) {
        Hit h = find(sents, "颱風|天災|不可抗力|停駛|取消|延誤|地震|停辦|延期",
                "(?:颱風|天災|不可抗力|停駛|延誤|地震|" + EVENT_CANCEL + ")"
                        + "[^。；]{0,40}(?:免收|免付|全額|不收|另行)");
        if (h != null) {
            return FieldAnswer.value("cancel_exceptions", textValue(h.sentence()), window(h));
        }
        return null;
    }

    // ---------- 個資 ----------

    private static final List<String> DATA_WORDS = List.of(
            "姓名", "身分證", "出生年月日", "生日", "性別", "電話", "手機", "地址", "電子郵件", "Email",
            "信用卡", "帳戶", "消費紀錄", "交易紀錄", "位置", "IP", "Cookie", "裝置", "職業", "財務",
            "護照", "乘車紀錄", "瀏覽紀錄", "病歷", "健康", "生物特徵");

    private FieldAnswer dataCollected(List<String> sents) {
        for (String s : sents) {
            if (isHeading(s) || (!s.contains("蒐集") && !s.contains("收集"))) {
                continue;
            }
            String lower = s.toLowerCase(Locale.ROOT);
            List<String> found = DATA_WORDS.stream().filter(w -> lower.contains(w.toLowerCase(Locale.ROOT))).toList();
            if (found.size() >= 2) {
                int first = found.stream().mapToInt(w -> lower.indexOf(w.toLowerCase(Locale.ROOT))).min().orElse(0);
                return FieldAnswer.value("data_collected", String.join("、", unique(found)),
                        window(s, first, first + 1));
            }
        }
        return null;
    }

    private static final List<String> RECIPIENTS = List.of(
            "關係企業", "子公司", "合作廠商", "合作夥伴", "委外廠商", "受託廠商", "第三人", "第三方",
            "母公司", "金融機構", "支付業者", "物流業者", "廣告合作", "政府機關");
    private static final Pattern SHARE_VERB = Pattern.compile("提供|分享|揭露|傳輸|交付|共享");
    private static final Pattern SHARE_NEGATED = Pattern.compile("(?:不會|不得|絕不)[^。；]{0,8}(?:提供|分享|揭露)");
    private static final Pattern EXCEPT = Pattern.compile("但|除");

    private FieldAnswer sharedWith(List<String> sents) {
        for (String s : sents) {
            if (isHeading(s) || !SHARE_VERB.matcher(s).find()) {
                continue;
            }
            Matcher negated = SHARE_NEGATED.matcher(s);
            boolean isNegated = negated.find();
            if (isNegated && !EXCEPT.matcher(s).find()) {
                continue;
            }
            List<String> found = RECIPIENTS.stream().filter(s::contains).toList();
            if (isNegated && !found.isEmpty()) {
                // 「不會提供予第三人，但依法令要求者除外」：回答整句，避免被讀成「會分享給第三人」
                return FieldAnswer.value("shared_with", textValue(s), window(s, negated.start(), negated.end()));
            }
            if (!found.isEmpty()) {
                int first = found.stream().mapToInt(s::indexOf).min().orElse(0);
                return FieldAnswer.value("shared_with", String.join("、", unique(found)),
                        window(s, first, first + 1));
            }
        }
        return null;
    }

    private FieldAnswer retention(List<String> sents) {
        Hit h = find(sents, "保存|保留|儲存",
                "(?:保存|保留|儲存)[^。；]{0,25}?(?:" + DURATION + "|特定目的消失|存續期間|期間屆滿|依法令規定)");
        if (h != null) {
            return FieldAnswer.value("retention", h.match().group(), window(h));
        }
        return null;
    }

    private static final String ABROAD = "境外|國外|海外|跨境|國際傳輸|其他國家";
    private static final String COUNTRIES = "日本|美國|新加坡|香港|澳門|中國|大陸|韓國|南韓|歐盟|歐洲|愛爾蘭|德國|英國|法國|荷蘭|"
            + "澳洲|加拿大|印度|越南|泰國|馬來西亞|菲律賓|印尼";
    // 「伺服器位於日本」「資料儲存於位於新加坡的資料中心」這類直接寫地點的說法
    private static final String STORED_AT =
            "(?:伺服器|主機|資料中心|雲端|資料|個人資料)[^。；]{0,15}(?:位於|設於|存放於|儲存於|傳輸至|傳送至)";

    private FieldAnswer crossBorder(List<String> sents) {
        Hit h = find(sents, ABROAD + "|" + COUNTRIES,
                "(?:不會|不得|未)[^。；]{0,15}(?:" + ABROAD + "|" + COUNTRIES + ")");
        if (h != null) {
            return FieldAnswer.no("cross_border", window(h));
        }
        h = find(sents, ABROAD, ABROAD);
        if (h != null) {
            return FieldAnswer.yes("cross_border", window(h));
        }
        h = find(sents, COUNTRIES, STORED_AT + "[^。；]{0,10}?(?:" + COUNTRIES + ")");
        if (h != null) {
            return FieldAnswer.yes("cross_border", window(h));
        }
        return null;
    }

    // ---------- 共同行銷 ----------

    private static final Pattern COMPANY = Pattern.compile("[一-鿿A-Za-z]{2,16}?(?:股份有限公司|有限公司)");
    private static final Pattern GIVER = Pattern.compile("提供予|提供給|分享予|分享給|交互運用於");

    private FieldAnswer partners(List<String> sents) {
        List<String> names = new ArrayList<>();
        String firstSent = null;
        int firstStart = 0;
        int firstEnd = 0;
        for (String s : sents) {
            if (isHeading(s)) {
                continue;
            }
            // 「A 公司將資料提供予 B、C」：A 是提供者，不是分享對象，只看「提供予」之後的部分
            Matcher giver = GIVER.matcher(s);
            int offset = giver.find() ? giver.end() : 0;
            Matcher m = COMPANY.matcher(s.substring(offset));
            while (m.find()) {
                String name = PREFIX.matcher(m.group()).replaceFirst("");
                if (name.length() < 6) {
                    continue;
                }
                names.add(name);
                if (firstSent == null) {
                    firstSent = s;
                    firstStart = m.start() + offset;
                    firstEnd = m.end() + offset;
                }
            }
        }
        names = unique(names);
        if (!names.isEmpty()) {
            return new FieldAnswer("partners", FieldAnswer.VALUE, String.join("、", names),
                    window(firstSent, firstStart, firstEnd), null, Map.of("count", names.size()));
        }
        Hit h = find(sents, "共同行銷|交互運用", "(?:關係企業|子公司|共享成員)");
        if (h != null) {
            return FieldAnswer.value("partners", h.match().group(), window(h));
        }
        return null;
    }

    private FieldAnswer canRefuse(List<String> sents) {
        Hit h = find(sents, "不同意|拒絕|不勾選", "(?:不同意|拒絕|未勾選|不勾選)[^。；]{0,15}(?:不影響|不會影響|仍可|仍得)");
        if (h != null) {
            return FieldAnswer.yes("can_refuse", window(h));
        }
        h = find(sents, "不同意|拒絕", "(?:不同意|拒絕)[^。；]{0,15}(?:無法|不得|將不予|不能)");
        if (h != null) {
            return FieldAnswer.no("can_refuse", window(h));
        }
        h = find(sents, "拒絕|撤回|退出|停止", "(?:得|可|可以)(?:隨時)?[^。；]{0,4}(?:拒絕|撤回|退出|停止)");
        if (h != null) {
            return FieldAnswer.yes("can_refuse", window(h));
        }
        return null;
    }

    private FieldAnswer withdrawMethod(List<String> sents) {
        Hit h = find(sents, "撤回|退出|停止|拒絕|變更",
                "(?:客服|專線|電話|網路銀行|行動銀行|臨櫃|分行|網站|App|APP|電子郵件|0800[-\\d]*)");
        if (h != null) {
            return FieldAnswer.value("withdraw_method", textValue(h.sentence()), window(h));
        }
        return null;
    }

    private FieldAnswer benefits(List<String> sents) {
        Hit h = find(sents, "優惠|回饋|專屬|折扣|推薦|權益|紅利", "優惠|回饋|專屬|折扣|推薦|紅利");
        if (h != null) {
            return FieldAnswer.value("benefits", textValue(h.sentence()), window(h));
        }
        return null;
    }

    // ---------- 會員 ----------

    private FieldAnswer autoRenew(List<String> sents) {
        Hit h = find(sents, "續約|續訂|續卡|展延|扣款", "(?:不會|不)\\s*自動(?:續約|續訂|續卡|展延|扣款)");
        if (h != null) {
            return FieldAnswer.no("auto_renew", window(h));
        }
        h = find(sents, "續約|續訂|續卡|展延|扣款", "自動(?:續約|續訂|續卡|展延|扣款)");
        if (h != null) {
            return FieldAnswer.yes("auto_renew", window(h));
        }
        return null;
    }

    private FieldAnswer termination(List<String> sents) {
        Hit h = find(sents, "終止|停權|停用|刪除|暫停", "(?:終止|停權|停用|刪除|暫停)[^。；]{0,20}(?:帳號|會員|服務|資格)");
        if (h != null) {
            return FieldAnswer.value("termination", textValue(h.sentence()), window(h));
        }
        return null;
    }

    private FieldAnswer dispute(List<String> sents) {
        Hit h = find(sents, "管轄|仲裁|調解|準據法|爭議", "[一-鿿]{2,8}地方法院|仲裁|調解|準據法");
        if (h != null) {
            return FieldAnswer.value("dispute", textValue(h.sentence()), window(h));
        }
        return null;
    }
}
