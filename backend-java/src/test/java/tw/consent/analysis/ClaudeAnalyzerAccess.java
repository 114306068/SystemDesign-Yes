package tw.consent.analysis;

import java.util.List;

/** 讓測試呼叫 ClaudeAnalyzer 的套件內方法（不需要 API 金鑰）。 */
public final class ClaudeAnalyzerAccess {
    private ClaudeAnalyzerAccess() {}

    public static List<FieldAnswer> parseResponse(String raw, List<FieldSpec> fields) {
        return ClaudeAnalyzer.parseResponse(raw, fields);
    }
}
