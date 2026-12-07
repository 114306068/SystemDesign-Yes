package tw.consent.tools;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import tw.consent.analysis.Analyzer;
import tw.consent.analysis.Classifier;
import tw.consent.analysis.FieldAnswer;
import tw.consent.analysis.FieldSpec;
import tw.consent.analysis.RuleAnalyzer;
import tw.consent.analysis.Verifier;
import tw.consent.config.AppSettings;
import tw.consent.service.Pipeline;
import tw.consent.service.ReferenceData;
import tw.consent.service.ReferenceData.DocTypeDef;
import tw.consent.text.TextUtils;

/**
 * 用人工標註的測試集（backend-java/goldset），計算每個欄位的準確率。
 *
 * <p>用法（在 backend-java 資料夾下）：
 * <pre>
 *   mvnw -q spring-boot:run -Dspring-boot.run.arguments=evaluate             評估規則式分析
 *   mvnw -q spring-boot:run -Dspring-boot.run.arguments="evaluate --llm"     評估 AI 分析（需設定 ANTHROPIC_API_KEY）
 *   mvnw -q spring-boot:run -Dspring-boot.run.arguments="evaluate --threshold 0.8"
 * </pre>
 *
 * <p>計分方式：
 * <ul>
 *   <li>判斷正確：狀態一致，且答案包含標註的數字與字詞</li>
 *   <li>無法判斷：系統選擇不回答。不算正確，但另外統計，因為「不說」比「說錯」安全</li>
 *   <li>判斷錯誤：顯示了答案，但答案是錯的（最需要避免的情況）</li>
 * </ul>
 */
public final class Evaluate {

    private Evaluate() {}

    /** 評估結果：分類正確數、文件總數、錯誤率（百分比）與完整報告文字 */
    public record Report(int classifiedCorrect, int documentCount, int wrongPercent, String text) {}

    private static class Tally {
        int correct;
        int abstain;
        int wrong;

        int total() {
            return correct + abstain + wrong;
        }
    }

    public static void main(String[] args) throws IOException {
        boolean llm = false;
        double threshold = 0.8;
        for (int i = 0; i < args.length; i++) {
            if ("--llm".equals(args[i])) {
                llm = true;
            } else if ("--threshold".equals(args[i]) && i + 1 < args.length) {
                threshold = Double.parseDouble(args[++i]);
            }
        }
        AppSettings settings = settingsFromEnv();
        Analyzer ai = null;
        if (llm) {
            ai = Pipeline.defaultAi(settings);
            if (ai == null) {
                System.err.println("請先設定 ANTHROPIC_API_KEY");
                System.exit(1);
            }
        }
        System.out.print(run(ai, settings, threshold).text());
    }

    static AppSettings settingsFromEnv() {
        AppSettings s = new AppSettings();
        String key = System.getenv("ANTHROPIC_API_KEY");
        s.setAnthropicApiKey(key == null ? "" : key);
        String model = System.getenv("ANTHROPIC_MODEL");
        if (model != null && !model.isBlank()) {
            s.setAnthropicModel(model);
        }
        String effort = System.getenv("ANTHROPIC_EFFORT");
        if (effort != null) {
            s.setAnthropicEffort(effort);
        }
        String runs = System.getenv("CONSENSUS_RUNS");
        if (runs != null && !runs.isBlank()) {
            s.setConsensusRuns(Integer.parseInt(runs.strip()));
        }
        return s;
    }

    /** 測試集資料夾；在 backend-java 或專案根目錄執行都找得到。 */
    public static Path goldsetDir() {
        for (String candidate : List.of("goldset", "backend-java/goldset")) {
            Path p = Path.of(candidate).toAbsolutePath().normalize();
            if (Files.isRegularFile(p.resolve("goldset.json"))) {
                return p;
            }
        }
        throw new IllegalStateException("找不到 goldset/goldset.json，請在 backend-java 資料夾下執行");
    }

    /** 讀取示範網站的條款頁面（打包在程式裡的 web/demo/terms）。 */
    public static String demoTerms(String name) throws IOException {
        try (InputStream in = Evaluate.class.getResourceAsStream("/web/demo/terms/" + name)) {
            if (in == null) {
                throw new IOException("找不到示範條款：" + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private record Loaded(String title, String body) {}

    private static Loaded load(Path goldset, String file) throws IOException {
        if (file.startsWith("demo:")) {
            String html = demoTerms(file.substring(5));
            TextUtils.HtmlText t = TextUtils.htmlToText(html);
            return new Loaded(t.title(), t.text());
        }
        String text = Files.readString(goldset.resolve(file), StandardCharsets.UTF_8);
        int nl = text.indexOf('\n');
        return nl < 0 ? new Loaded(text, "") : new Loaded(text.substring(0, nl), text.substring(nl + 1));
    }

    private static String judge(FieldAnswer answer, JsonNode expected) {
        if ("undetermined".equals(answer.status())) {
            return "abstain";
        }
        if (!answer.status().equals(expected.path("status").asText())) {
            return "wrong";
        }
        String value = answer.value() == null ? "" : answer.value();
        List<String> numbers = TextUtils.numbersIn(value);
        for (JsonNode d : expected.path("digits")) {
            if (!numbers.contains(d.asText())) {
                return "wrong";
            }
        }
        for (JsonNode w : expected.path("contains")) {
            if (!value.contains(w.asText())) {
                return "wrong";
            }
        }
        return "correct";
    }

    public static Report run(Analyzer ai, AppSettings settings, double threshold) throws IOException {
        Path goldset = goldsetDir();
        Map<String, DocTypeDef> types = new LinkedHashMap<>();
        Map<String, String> labels = new LinkedHashMap<>();
        for (DocTypeDef t : ReferenceData.DOC_TYPES) {
            types.put(t.key(), t);
            for (FieldSpec f : t.fields()) {
                labels.put(f.key(), f.label());
            }
        }

        JsonNode gold = new ObjectMapper().readTree(
                Files.readString(goldset.resolve("goldset.json"), StandardCharsets.UTF_8));
        RuleAnalyzer rules = new RuleAnalyzer();
        Map<String, Tally> tally = new LinkedHashMap<>();
        int classOk = 0;
        int docCount = 0;
        List<String> mistakes = new ArrayList<>();

        for (JsonNode doc : gold.path("documents")) {
            docCount++;
            String file = doc.path("file").asText();
            String docType = doc.path("doc_type").asText();
            Loaded loaded = load(goldset, file);
            String text = TextUtils.normalize(loaded.body());
            if (Classifier.classify(loaded.title(), text).equals(docType)) {
                classOk++;
            }
            DocTypeDef type = types.get(docType);
            List<FieldSpec> fields = type.fields(); // 用正確類型評估欄位，避免分類錯誤連帶影響
            List<FieldAnswer> ruleAnswers = rules.analyze(text, docType, type.name(), fields);
            List<FieldAnswer> answers;
            if (ai == null) {
                answers = new ArrayList<>();
                for (int i = 0; i < fields.size(); i++) {
                    answers.add(Verifier.verify(ruleAnswers.get(i), fields.get(i), text,
                            settings.getMaxQuoteChars()).answer());
                }
            } else {
                // 和網站用同一套流程：同時分析數次、驗證、取共識
                answers = Pipeline.runAiConsensus(ai, text, docType, type.name(), fields, ruleAnswers, settings);
            }
            for (int i = 0; i < fields.size(); i++) {
                FieldSpec f = fields.get(i);
                JsonNode expected = doc.path("expected").get(f.key());
                if (expected == null) {
                    continue;
                }
                FieldAnswer ans = answers.get(i);
                String outcome = judge(ans, expected);
                Tally t = tally.computeIfAbsent(f.key(), k -> new Tally());
                switch (outcome) {
                    case "correct" -> t.correct++;
                    case "abstain" -> t.abstain++;
                    default -> {
                        t.wrong++;
                        mistakes.add("- " + file + "｜" + labels.get(f.key()) + "：系統回答 " + ans.status() + " "
                                + (ans.value() == null ? "" : ans.value()) + "，正確應為 " + expected);
                    }
                }
            }
        }

        StringBuilder out = new StringBuilder();
        out.append("分析方式：").append(ai != null ? "AI（" + settings.getAnthropicModel() + "）" : "規則式").append('\n');
        out.append("文件分類正確：").append(classOk).append('/').append(docCount).append("\n\n");
        out.append("| 欄位 | 正確 | 無法判斷 | 錯誤 | 準確率 |\n| --- | --- | --- | --- | --- |\n");
        Tally total = new Tally();
        List<String> low = new ArrayList<>();
        for (Map.Entry<String, String> e : labels.entrySet()) {
            Tally t = tally.get(e.getKey());
            if (t == null) {
                continue;
            }
            double acc = (double) t.correct / t.total();
            total.correct += t.correct;
            total.abstain += t.abstain;
            total.wrong += t.wrong;
            out.append(String.format("| %s | %d | %d | %d | %d%% |%n", e.getValue(), t.correct, t.abstain, t.wrong,
                    Math.round(acc * 100)));
            if (acc < threshold) {
                low.add(e.getValue());
            }
        }
        int n = total.total();
        int wrongPercent = (int) Math.round(100.0 * total.wrong / n);
        out.append(String.format("| **合計** | %d | %d | %d | %d%% |%n", total.correct, total.abstain, total.wrong,
                Math.round(100.0 * total.correct / n)));
        out.append("\n顯示了答案但答案錯誤的比例：").append(wrongPercent).append("%\n");
        if (!mistakes.isEmpty()) {
            out.append("\n判斷錯誤的項目：\n").append(String.join("\n", mistakes)).append('\n');
        }
        if (!low.isEmpty()) {
            out.append(String.format("%n準確率低於 %d%% 的欄位（建議先在管理後台停用）：%s%n",
                    Math.round(threshold * 100), String.join("、", low)));
        }
        return new Report(classOk, docCount, wrongPercent, out.toString());
    }
}
