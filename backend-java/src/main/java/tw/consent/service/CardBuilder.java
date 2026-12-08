package tw.consent.service;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;

import tw.consent.analysis.FieldAnswer;
import tw.consent.config.AppSettings;
import tw.consent.model.AnalysisResult.Confidence;
import tw.consent.model.AnalysisResult;
import tw.consent.model.CheckField;
import tw.consent.model.CorporateGroup;
import tw.consent.model.DocType;
import tw.consent.model.TermsVersion;
import tw.consent.repo.AnalysisResultRepo;
import tw.consent.repo.CheckFieldRepo;
import tw.consent.repo.CorporateGroupRepo;
import tw.consent.repo.DocTypeRepo;

/**
 * 產生十秒卡片的資料（對應 DFD 3.0）：把資料庫裡的分析結果整理成擴充功能、網頁版、管理後台要顯示的格式。
 * 只讀取資料、不修改。
 */
@Service
public class CardBuilder {

    public static final String DISCLAIMER = "本卡片只摘錄條款內容，不構成法律意見，一切以條款原文為準。";

    public static final Map<String, String> CONFIDENCE_LABELS = Map.of(
            Confidence.CONFIRMED, "人工已確認",
            Confidence.COMMUNITY, "使用者已確認",
            Confidence.AI, "AI 初判",
            Confidence.RULES, "規則判斷");

    public static final Map<String, String> STATUS_TEXT = Map.of(
            FieldAnswer.YES, "是",
            FieldAnswer.NO, "否",
            FieldAnswer.NOT_MENTIONED, "條款未提及",
            FieldAnswer.UNDETERMINED, "無法判斷");

    private final AppSettings settings;
    private final AnalysisResultRepo results;
    private final DocTypeRepo docTypes;
    private final CheckFieldRepo checkFields;
    private final CorporateGroupRepo groups;

    public CardBuilder(AppSettings settings, AnalysisResultRepo results, DocTypeRepo docTypes,
                       CheckFieldRepo checkFields, CorporateGroupRepo groups) {
        this.settings = settings;
        this.results = results;
        this.docTypes = docTypes;
        this.checkFields = checkFields;
        this.groups = groups;
    }

    public static String localDate(Instant t, String tz) {
        return t.atZone(ZoneId.of(tz)).toLocalDate().toString();
    }

    private Map<String, CheckField> allFields() {
        return checkFields.findAll().stream().collect(Collectors.toMap(c -> c.key, Function.identity()));
    }

    /** 某版本的分析結果，依欄位順序排列 */
    public List<AnalysisResult> sortedResults(TermsVersion version) {
        Map<String, CheckField> fields = allFields();
        return results.findByVersionId(version.id).stream()
                .sorted(Comparator.comparingInt(r -> fields.containsKey(r.fieldKey) ? fields.get(r.fieldKey).sortOrder : 0))
                .toList();
    }

    /** 一份條款的卡片：文件類型、分析日期，以及每個欄位的答案與引文。 */
    public Map<String, Object> documentCard(TermsVersion version, String url) {
        DocType docType = docTypes.findById(version.docTypeKey).orElseThrow();
        List<CorporateGroup> allGroups = groups.findAll();
        List<Map<String, Object>> fields = new ArrayList<>();
        for (AnalysisResult r : sortedResults(version)) {
            Map<String, Object> item = resultToMap(r);
            if ("partners".equals(r.fieldKey) && r.value != null && !r.value.isEmpty()) {
                item.put("groups", matchGroups(r.value, allGroups));
                item.put("count", (int) splitList(r.value).count());
            }
            fields.add(item);
        }
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("url", url);
        card.put("title", version.title);
        card.put("content_hash", version.contentHash);
        card.put("doc_type", docType.key);
        card.put("doc_type_name", docType.name);
        card.put("analyzed_at", localDate(version.createdAt, settings.getTimezone()));
        card.put("analyzer", version.analyzer);
        card.put("truncated", version.truncated);
        card.put("fields", fields);
        return card;
    }

    /** 讀不到或不能分析的文件，卡片上只顯示錯誤說明。 */
    public static Map<String, Object> errorCard(String url, String title, String error) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("url", url);
        m.put("title", title);
        m.put("error", error);
        return m;
    }

    /** 一個欄位的答案 */
    public Map<String, Object> resultToMap(AnalysisResult r) {
        CheckField field = checkFields.findById(r.fieldKey).orElseThrow();
        boolean undetermined = FieldAnswer.UNDETERMINED.equals(r.status);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("result_id", r.id);
        m.put("key", r.fieldKey);
        m.put("label", field.label);
        m.put("kind", field.kind);
        m.put("status", r.status);
        m.put("value", r.value);
        m.put("quote", r.quote);
        m.put("quote_start", r.quoteStart);
        m.put("confidence", undetermined ? FieldAnswer.UNDETERMINED : r.confidence);
        m.put("confidence_label", undetermined ? "無法判斷" : CONFIDENCE_LABELS.getOrDefault(r.confidence, ""));
        m.put("confirm_votes", r.confirmVotes);
        return m;
    }

    /** 一個勾選框背後所有文件的總覽：幾份文件、分享給幾家公司、涉及哪些企業集團。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> overview(List<Map<String, Object>> documents) {
        Set<String> partners = new HashSet<>();
        TreeSet<String> groupNames = new TreeSet<>();
        for (Map<String, Object> d : documents) {
            for (Map<String, Object> f : (List<Map<String, Object>>) d.getOrDefault("fields", List.of())) {
                Object value = f.get("value");
                if ("partners".equals(f.get("key")) && value instanceof String v && !v.isEmpty()
                        && FieldAnswer.VALUE.equals(f.get("status"))) {
                    splitList(v).forEach(partners::add);
                    for (Map<String, Object> g : (List<Map<String, Object>>) f.getOrDefault("groups", List.of())) {
                        groupNames.add((String) g.get("name"));
                    }
                }
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("document_count", documents.size());
        m.put("partner_count", partners.size());
        m.put("groups", new ArrayList<>(groupNames));
        return m;
    }

    static Stream<String> splitList(String value) {
        return Arrays.stream(value.split("、")).filter(v -> !v.isEmpty());
    }

    static List<Map<String, Object>> matchGroups(String value, List<CorporateGroup> allGroups) {
        List<Map<String, Object>> matched = new ArrayList<>();
        for (CorporateGroup g : allGroups) {
            long hits = g.members.stream().filter(value::contains).count();
            if (hits > 0) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", g.name);
                m.put("matched", hits);
                m.put("total_members", g.members.size());
                matched.add(m);
            }
        }
        return matched;
    }

    /** 比較兩個版本：哪些欄位的答案變了、多了幾段、少了幾段。 */
    public Map<String, Object> diffVersions(TermsVersion old, TermsVersion current) {
        Map<String, AnalysisResult> oldByKey = new HashMap<>();
        for (AnalysisResult r : results.findByVersionId(old.id)) {
            oldByKey.put(r.fieldKey, r);
        }
        List<Map<String, Object>> changedFields = new ArrayList<>();
        for (AnalysisResult r : sortedResults(current)) {
            AnalysisResult o = oldByKey.get(r.fieldKey);
            if (o == null || !o.status.equals(r.status) || !nullToEmpty(o.value).equals(nullToEmpty(r.value))) {
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("key", r.fieldKey);
                c.put("label", checkFields.findById(r.fieldKey).map(f -> f.label).orElse(r.fieldKey));
                c.put("before", o == null ? null : answerText(o));
                c.put("after", answerText(r));
                changedFields.add(c);
            }
        }
        Set<String> oldP = new HashSet<>(old.paragraphHashes);
        Set<String> newP = new HashSet<>(current.paragraphHashes);
        Map<String, Object> diff = new LinkedHashMap<>();
        diff.put("previous_hash", old.contentHash);
        diff.put("previous_analyzed_at", localDate(old.createdAt, settings.getTimezone()));
        diff.put("changed_paragraphs", newP.stream().filter(p -> !oldP.contains(p)).count());
        diff.put("removed_paragraphs", oldP.stream().filter(p -> !newP.contains(p)).count());
        diff.put("changed_fields", changedFields);
        return diff;
    }

    private static String answerText(AnalysisResult r) {
        return r.value != null && !r.value.isEmpty() ? r.value : STATUS_TEXT.getOrDefault(r.status, r.status);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
