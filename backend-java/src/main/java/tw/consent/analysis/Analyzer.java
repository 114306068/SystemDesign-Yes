package tw.consent.analysis;

import java.util.List;

/** 分析器：規則式分析或 AI 分析。每個欄位都回傳一個答案，順序與 fields 相同。 */
public interface Analyzer {

    /** 分析器名稱，例如 rules 或 llm:claude-haiku-5-5 */
    String name();

    List<FieldAnswer> analyze(String text, String docType, String docTypeName, List<FieldSpec> fields);
}
