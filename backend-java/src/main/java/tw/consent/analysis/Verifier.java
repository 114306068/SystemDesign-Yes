package tw.consent.analysis;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tw.consent.text.TextUtils;
import tw.consent.text.TextUtils.Span;

/**
 * 原文驗證（grounded extraction）。
 *
 * <p>AI 或規則給出的每個答案，都要通過程式檢查才會顯示：
 * <ol>
 *   <li>引文必須逐字存在於條款原文（忽略空白差異）。</li>
 *   <li>答案裡的每個數字，都必須出現在引文裡。</li>
 *   <li>數字欄位再和規則式分析交叉比對，不一致就不顯示。</li>
 * </ol>
 * 任何一項不通過，該欄位改為「無法判斷，請看原文」，並記下原因給管理員。
 */
public final class Verifier {

    private Verifier() {}

    /** 驗證後的答案，以及引文在原文中的起始位置（沒有引文時為 null）。 */
    public record Verified(FieldAnswer answer, Integer quoteStart) {}

    public static Verified verify(FieldAnswer answer, FieldSpec field, String normalized, int maxQuote) {
        return verify(answer, field, normalized, maxQuote, null);
    }

    /** 逐欄驗證一組答案（answers 與 fields 的順序相同）。 */
    public static List<Verified> verifyAll(List<FieldAnswer> answers, List<FieldSpec> fields, String normalized,
                                           int maxQuote) {
        return verifyAll(answers, fields, normalized, maxQuote, null);
    }

    /** 逐欄驗證一組 AI 答案，並和同一欄的規則答案比對數字（ruleAnswers 可為 null）。 */
    public static List<Verified> verifyAll(List<FieldAnswer> answers, List<FieldSpec> fields, String normalized,
                                           int maxQuote, List<FieldAnswer> ruleAnswers) {
        List<Verified> out = new ArrayList<>(fields.size());
        for (int i = 0; i < fields.size(); i++) {
            out.add(verify(answers.get(i), fields.get(i), normalized, maxQuote,
                    ruleAnswers == null ? null : ruleAnswers.get(i)));
        }
        return out;
    }

    /** 只取出驗證後的答案 */
    public static List<FieldAnswer> answersOf(List<Verified> verified) {
        List<FieldAnswer> out = new ArrayList<>(verified.size());
        verified.forEach(v -> out.add(v.answer()));
        return out;
    }

    public static Verified verify(FieldAnswer answer, FieldSpec field, String normalized, int maxQuote,
                                  FieldAnswer ruleAnswer) {
        if (!answer.isGrounded()) {
            return new Verified(new FieldAnswer(answer.key(), answer.status(), null, null, answer.note(), null), null);
        }
        if (answer.quote() == null || answer.quote().isEmpty()) {
            return reject(answer, "沒有提供原文引文");
        }
        Span span = TextUtils.locateQuote(answer.quote(), normalized);
        if (span == null) {
            return reject(answer, "引文不在條款原文中");
        }

        if (FieldAnswer.VALUE.equals(answer.status())) {
            if (answer.value() == null || answer.value().isEmpty()) {
                return reject(answer, "沒有提供答案內容");
            }
            String quoteDigits = TextUtils.compact(normalized.substring(span.start(), span.end())).replace(",", "");
            for (String n : TextUtils.numbersIn(answer.value())) {
                if (!quoteDigits.contains(n)) {
                    return reject(answer, "答案中的數字 " + n + " 不在引文中");
                }
            }
        }

        if (field.numeric() && ruleAnswer != null && FieldAnswer.VALUE.equals(ruleAnswer.status())
                && FieldAnswer.VALUE.equals(answer.status())) {
            Set<String> aiNumbers = new HashSet<>(TextUtils.numbersIn(answer.value()));
            Set<String> ruleNumbers = new HashSet<>(TextUtils.numbersIn(ruleAnswer.value()));
            if (!aiNumbers.isEmpty() && !ruleNumbers.isEmpty() && disjoint(aiNumbers, ruleNumbers)) {
                return reject(answer, "AI 與規則比對的數字不一致");
            }
        }

        // 只保存短引文（資料最小化），而且保存的是原文中的真實片段
        String storedQuote = normalized.substring(span.start(), Math.min(span.end(), span.start() + maxQuote));
        return new Verified(new FieldAnswer(answer.key(), answer.status(), answer.value(), storedQuote, null,
                answer.extra()), span.start());
    }

    private static boolean disjoint(Set<String> a, Set<String> b) {
        for (String x : a) {
            if (b.contains(x)) {
                return false;
            }
        }
        return true;
    }

    private static Verified reject(FieldAnswer answer, String reason) {
        return new Verified(FieldAnswer.undetermined(answer.key(), reason), null);
    }

    /**
     * 兩次分析的答案是否一致。
     * 狀態不同（例如一次說「是」、一次說「否」或「未提及」）一律算不一致。
     * 「值」的欄位，AI 每次的用字會有些微差異，所以不要求逐字相同：
     * 數字欄位比較答案中的數字；文字欄位比較兩次是否引用原文同一段。
     */
    static boolean agree(FieldAnswer a, FieldAnswer b, FieldSpec field, String normalized) {
        if (a.sameAnswer(b)) {
            return true;
        }
        if (!a.status().equals(b.status()) || !FieldAnswer.VALUE.equals(a.status())) {
            return false;
        }
        if (field.numeric()) {
            Set<String> na = new HashSet<>(TextUtils.numbersIn(a.value()));
            Set<String> nb = new HashSet<>(TextUtils.numbersIn(b.value()));
            return !na.isEmpty() && na.equals(nb);
        }
        if (normalized != null && a.quote() != null && b.quote() != null) {
            Span sa = TextUtils.locate(a.quote(), normalized);
            Span sb = TextUtils.locate(b.quote(), normalized);
            if (sa == null || sb == null) {
                return false;
            }
            // 引文重疊，或引用的是同一句話，就算指向原文同一段
            return sa.overlaps(sb) || sentenceOf(sa, normalized).equals(sentenceOf(sb, normalized));
        }
        return false;
    }

    private static final Pattern SENTENCE_BREAK = Pattern.compile("[。；！？!?;\\n]");

    /** 引文所在句子的範圍（從前一個句號之後，到引文結束後的第一個句號）。 */
    private static Span sentenceOf(Span span, String normalized) {
        Matcher m = SENTENCE_BREAK.matcher(normalized);
        int lo = 0;
        m.region(0, span.start());
        while (m.find()) {
            lo = m.end();
        }
        m.reset();
        int hi = m.find(Math.max(span.end() - 1, span.start())) ? m.end() : normalized.length();
        return new Span(lo, hi);
    }

    /**
     * 多次分析取共識。
     *
     * <p>每次答案都一致就採用。不一致時，在不降低安全性的前提下仍盡量給出答案：
     * <ol>
     *   <li>有一次的答案和規則式分析（已通過原文驗證）一致：採用那一次，兩種方法互相印證。</li>
     *   <li>非是／否欄位：只有一次找到答案、而且引文已逐字對上原文，其他次只是沒找到：採用找到的那一次。</li>
     * </ol>
     * 其他情況（例如兩次給出不同的答案，或是／否題答案相反）仍標為無法判斷。
     */
    public static List<FieldAnswer> consensus(List<List<FieldAnswer>> runs, List<FieldSpec> fields,
                                              String normalized, List<FieldAnswer> ruleAnswers) {
        if (runs.size() == 1) {
            return runs.get(0);
        }
        List<FieldAnswer> out = new ArrayList<>();
        for (int i = 0; i < fields.size(); i++) {
            FieldSpec f = fields.get(i);
            List<FieldAnswer> answers = new ArrayList<>();
            for (List<FieldAnswer> run : runs) {
                answers.add(run.get(i));
            }
            FieldAnswer first = answers.get(0);
            if (answers.stream().skip(1).allMatch(a -> agree(first, a, f, normalized))) {
                out.add(first);
                continue;
            }
            FieldAnswer rule = ruleAnswers != null ? ruleAnswers.get(i) : null;
            if (rule != null && rule.isGrounded()) {
                FieldAnswer match = answers.stream()
                        .filter(a -> a.isGrounded() && agree(a, rule, f, normalized))
                        .findFirst().orElse(null);
                if (match != null) {
                    out.add(match);
                    continue;
                }
            }
            List<FieldAnswer> grounded = answers.stream().filter(FieldAnswer::isGrounded).toList();
            // 沒有給出答案的那幾次，狀態只可能是未提及或無法判斷
            if (!"yesno".equals(f.kind()) && !grounded.isEmpty()
                    && grounded.stream().skip(1).allMatch(g -> agree(grounded.get(0), g, f, normalized))) {
                out.add(grounded.get(0));
                continue;
            }
            out.add(FieldAnswer.undetermined(f.key(), "多次分析的答案不一致"));
        }
        return out;
    }

    public static List<FieldAnswer> consensus(List<List<FieldAnswer>> runs, List<FieldSpec> fields) {
        return consensus(runs, fields, null, null);
    }
}
