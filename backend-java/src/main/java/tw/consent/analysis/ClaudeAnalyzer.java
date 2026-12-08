package tw.consent.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * AI 分析器（DFD 2.4）：請 Claude 逐欄位回答，並且每個答案都要附上原文引文。
 *
 * <p>AI 只能填固定欄位、只能回答固定狀態，自由文字越少，捏造的空間越小。
 * AI 的輸出之後一律交給 {@link Verifier} 用程式驗證，不直接相信。
 */
public class ClaudeAnalyzer implements Analyzer {

    static final String SYSTEM_PROMPT = """
            你是條款摘錄助手。你只能根據使用者提供的條款原文回答，不能使用外部知識，也不能給建議。

            對每個欄位，回傳以下其中一種 status：
            - "yes"：條款明確寫了是
            - "no"：條款明確寫了否
            - "value"：條款寫了一個具體的值（金額、期限、名單、簡短描述）
            - "not_mentioned"：條款沒有提到
            - "undetermined"：條款有提到但寫得模糊、互相矛盾，無法確定

            規則：
            1. status 為 yes、no、value 時，必須提供 quote：從原文逐字複製的一段連續文字，不超過 80 個字，不可改寫、不可合併多段、不可使用省略號。
            2. value 欄位用條款裡的原始數字與用語，不要換算，不要加上原文沒有的數字；盡量簡短（30 字以內），名單用「、」分隔。
            3. 條款有寫清楚就直接回答 yes、no 或 value，不需要條款用和問題一模一樣的字眼；可以從同一段文字直接讀出的意思也算寫清楚。
            4. 只有在條款寫法模糊或前後矛盾時才回答 undetermined；條款完全沒寫才回答 not_mentioned。不要猜測條款沒寫的內容。
            5. 只輸出 JSON，不要有其他文字。""";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern JSON_OBJECT = Pattern.compile("\\{.*\\}", Pattern.DOTALL);

    private final AnthropicClient client;
    private final String model;
    private final String effort;

    public ClaudeAnalyzer(String apiKey, String model, String effort) {
        this.client = AnthropicOkHttpClient.builder().apiKey(apiKey).build();
        this.model = model;
        this.effort = effort;
    }

    @Override
    public String name() {
        return "llm:" + model;
    }

    static String buildPrompt(String text, String docTypeName, List<FieldSpec> fields) {
        String fieldLines = fields.stream()
                .map(f -> "- key=\"" + f.key() + "\"，問題：" + f.question() + "（回答形式：" + f.kind() + "）")
                .collect(Collectors.joining("\n"));
        return "文件類型：" + docTypeName + "\n\n"
                + "請回答以下欄位：\n" + fieldLines + "\n\n"
                + "輸出格式：\n"
                + "{\"fields\": [{\"key\": \"...\", \"status\": \"...\", \"value\": \"... 或 null\", \"quote\": \"... 或 null\"}]}\n\n"
                + "<條款原文>\n" + text + "\n</條款原文>";
    }

    /** 解析 AI 的回應。格式不對的地方一律視為「無法判斷」，不讓錯誤的答案通過。 */
    static List<FieldAnswer> parseResponse(String raw, List<FieldSpec> fields) {
        Matcher m = JSON_OBJECT.matcher(raw);
        if (!m.find()) {
            throw new IllegalArgumentException("AI 回應中找不到 JSON");
        }
        JsonNode data;
        try {
            data = JSON.readTree(m.group());
        } catch (Exception e) {
            throw new IllegalArgumentException("AI 回應的 JSON 格式錯誤", e);
        }
        Map<String, FieldAnswer> byKey = new HashMap<>();
        for (JsonNode item : data.path("fields")) {
            String key = item.path("key").asText(null);
            String status = item.path("status").asText("");
            if (!FieldAnswer.STATUSES.contains(status)) {
                status = FieldAnswer.UNDETERMINED;
            }
            JsonNode v = item.get("value");
            String value;
            if (v == null || v.isNull()) {
                value = null;
            } else if (v.isArray()) {
                List<String> parts = new ArrayList<>();
                v.forEach(x -> parts.add(x.asText()));
                value = String.join("、", parts);
            } else {
                value = v.asText();
            }
            if (value != null && (value.isEmpty() || value.equals("null"))) {
                value = null;
            }
            JsonNode q = item.get("quote");
            String quote = q == null || q.isNull() || q.asText().isEmpty() ? null : q.asText();
            byKey.put(key, new FieldAnswer(key, status, value, quote));
        }
        return fields.stream()
                .map(f -> byKey.getOrDefault(f.key(), FieldAnswer.undetermined(f.key(), "AI 沒有回答此欄位")))
                .toList();
    }

    @Override
    public List<FieldAnswer> analyze(String text, String docType, String docTypeName, List<FieldSpec> fields) {
        MessageCreateParams.Builder params = MessageCreateParams.builder()
                .model(model)
                // 新版模型會先思考再回答，思考也算在 max_tokens 內，要留夠空間，否則 JSON 會被截斷。
                // 注意：新版模型不接受 temperature 等取樣參數（會回傳 400），不要加。
                .maxTokens(16000L)
                .system(SYSTEM_PROMPT)
                .addUserMessage(buildPrompt(text, docTypeName.isEmpty() ? docType : docTypeName, fields));
        if (effort != null && !effort.isBlank()) {
            // 摘錄工作不需要長時間思考；effort 越低回應越快
            params.outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(effort)).build());
        }
        Message message = client.messages().create(params.build());
        StopReason stop = message.stopReason().orElse(null);
        if (StopReason.REFUSAL.equals(stop)) {
            throw new IllegalStateException("AI 拒絕分析這份文件");
        }
        if (StopReason.MAX_TOKENS.equals(stop)) {
            throw new IllegalStateException("AI 回應太長被截斷");
        }
        StringBuilder raw = new StringBuilder();
        for (ContentBlock block : message.content()) {
            block.text().ifPresent(t -> raw.append(t.text()));
        }
        return parseResponse(raw.toString(), fields);
    }
}
