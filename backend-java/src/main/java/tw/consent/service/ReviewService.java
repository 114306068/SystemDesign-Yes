package tw.consent.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tw.consent.analysis.FieldAnswer;
import tw.consent.config.AppSettings;
import tw.consent.model.AnalysisResult.Confidence;
import tw.consent.model.AnalysisResult;
import tw.consent.model.CorrectionLog;
import tw.consent.model.ErrorReport;
import tw.consent.model.SourceVersionHistory;
import tw.consent.model.TermsVersion;
import tw.consent.repo.AnalysisResultRepo;
import tw.consent.repo.CorrectionLogRepo;
import tw.consent.repo.ErrorReportRepo;
import tw.consent.repo.SourceVersionHistoryRepo;
import tw.consent.repo.TermsSourceRepo;
import tw.consent.repo.TermsVersionRepo;
import tw.consent.text.TextUtils;

/**
 * 審核與校正（DFD 5.0）：管理員處理使用者回報與「無法判斷」的欄位。
 *
 * <p>每次校正或確認都會寫一筆修正紀錄（修改前後的內容與理由），並把相關回報結案。
 * 校正為是／否／數值時必須附上引文；有提供原網址的條款文字時，引文必須真的出現在其中。
 */
@Service
public class ReviewService {

    private static final Set<String> NEEDS_QUOTE = Set.of(FieldAnswer.YES, FieldAnswer.NO, FieldAnswer.VALUE);

    private final AppSettings settings;
    private final Pipeline pipeline;
    private final CardBuilder cards;
    private final TermsVersionRepo versions;
    private final TermsSourceRepo sources;
    private final AnalysisResultRepo results;
    private final ErrorReportRepo reports;
    private final CorrectionLogRepo logs;
    private final SourceVersionHistoryRepo history;

    public ReviewService(AppSettings settings, Pipeline pipeline, CardBuilder cards, TermsVersionRepo versions,
                         TermsSourceRepo sources, AnalysisResultRepo results, ErrorReportRepo reports,
                         CorrectionLogRepo logs, SourceVersionHistoryRepo history) {
        this.settings = settings;
        this.pipeline = pipeline;
        this.cards = cards;
        this.versions = versions;
        this.sources = sources;
        this.results = results;
        this.reports = reports;
        this.logs = logs;
        this.history = history;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> stats() {
        Map<String, Object> byConfidence = new LinkedHashMap<>();
        for (Object[] row : results.countByConfidence()) {
            byConfidence.put((String) row[0], row[1]);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("versions", versions.count());
        m.put("sources", sources.count());
        m.put("results", results.count());
        m.put("undetermined", results.countByStatus(FieldAnswer.UNDETERMINED));
        m.put("pending_reports", reports.countByStatus(ErrorReport.Status.PENDING));
        m.put("by_confidence", byConfidence);
        m.put("analyzer", pipeline.analyzerName());
        return m;
    }

    /** 待審核清單：有人回報的、或系統判斷不確定的欄位，依回報數與熱門程度排序。 */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> queue() {
        Set<Long> pendingIds = reports.findByStatus(ErrorReport.Status.PENDING).stream().map(r -> r.resultId)
                .collect(Collectors.toSet());
        List<Map<String, Object>> out = new ArrayList<>();
        for (AnalysisResult r : results.findReviewQueue(FieldAnswer.UNDETERMINED,
                pendingIds.isEmpty() ? Set.of(-1L) : pendingIds, Confidence.CONFIRMED)) {
            TermsVersion v = versions.findById(r.versionId).orElseThrow();
            Map<String, Object> item = cards.resultToMap(r);
            item.put("note", r.note);
            item.put("doc_title", v.title);
            item.put("version_hits", v.hits);
            item.put("sources", sourcesOf(v));
            List<Map<String, Object>> rs = new ArrayList<>();
            for (ErrorReport e : reports.findByResultIdAndStatus(r.id, ErrorReport.Status.PENDING)) {
                Map<String, Object> rm = new LinkedHashMap<>();
                rm.put("id", e.id);
                rm.put("message", e.message);
                rm.put("created_at", e.createdAt.toString());
                rs.add(rm);
            }
            item.put("reports", rs);
            out.add(item);
        }
        out.sort(Comparator.<Map<String, Object>>comparingInt(x -> -((List<?>) x.get("reports")).size())
                .thenComparingInt(x -> -((Integer) x.get("version_hits"))));
        return out;
    }

    /** 最常被查詢的條款版本與它們的分析結果 */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> versionList() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (TermsVersion v : versions.findTop200ByOrderByHitsDesc()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", v.id);
            m.put("title", v.title);
            m.put("doc_type", v.docTypeKey);
            m.put("hits", v.hits);
            m.put("analyzer", v.analyzer);
            m.put("created_at", v.createdAt.toString());
            m.put("content_hash", v.contentHash);
            m.put("sources", sourcesOf(v));
            List<Map<String, Object>> fields = new ArrayList<>();
            for (AnalysisResult r : cards.sortedResults(v)) {
                Map<String, Object> f = cards.resultToMap(r);
                f.put("note", r.note);
                fields.add(f);
            }
            m.put("fields", fields);
            out.add(m);
        }
        return out;
    }

    /** 管理員填入正確答案，標為人工已確認，相關回報結案為「已修正」。 */
    @Transactional
    public Map<String, Object> correct(Long resultId, String status, String value, String quote, String reason,
                                       String sourceText) {
        AnalysisResult result = FeedbackService.findResult(results, resultId);
        Integer quoteStart = null;
        if (NEEDS_QUOTE.contains(status)) {
            if (quote == null || quote.isEmpty()) {
                throw ServiceException.invalid("是／否／數值的判斷必須附上原文引文");
            }
            if (sourceText != null && !sourceText.isEmpty()) {
                TextUtils.Span span = TextUtils.locate(quote, TextUtils.normalize(sourceText));
                if (span == null) {
                    throw ServiceException.invalid("引文不在原網址的條款文字中，請確認後再送出");
                }
                quoteStart = span.start();
            }
        }
        Map<String, Object> before = snapshot(result);
        result.status = status;
        result.value = FieldAnswer.VALUE.equals(status) ? value : null;
        result.quote = quote == null || quote.isEmpty() ? null : TextUtils.truncate(quote, settings.getMaxQuoteChars());
        result.quoteStart = quoteStart;
        result.confidence = Confidence.CONFIRMED;
        result.note = null;
        result.updatedAt = Instant.now();
        results.save(result);
        log(result, before, reason == null || reason.isEmpty() ? "人工校正" : reason);
        resolveReports(result.id, ErrorReport.Status.CORRECTED);
        return cards.resultToMap(result);
    }

    /** 原判斷正確：標為人工已確認，並把待處理的回報結案為不成立。 */
    @Transactional
    public Map<String, Object> approve(Long resultId) {
        AnalysisResult result = FeedbackService.findResult(results, resultId);
        if (FieldAnswer.UNDETERMINED.equals(result.status)) {
            throw ServiceException.invalid("「無法判斷」的欄位請用校正功能填入正確答案");
        }
        Map<String, Object> before = snapshot(result);
        result.confidence = Confidence.CONFIRMED;
        results.save(result);
        log(result, before, "確認原判斷正確");
        resolveReports(result.id, ErrorReport.Status.REJECTED);
        return cards.resultToMap(result);
    }

    /** 某個欄位的修正紀錄 */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> correctionLogs(Long resultId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CorrectionLog l : logs.findByResultIdOrderById(resultId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("before", l.before);
            m.put("after", l.after);
            m.put("reason", l.reason);
            m.put("created_at", l.createdAt.toString());
            out.add(m);
        }
        return out;
    }

    // ---------- 輔助函式 ----------

    private List<Map<String, Object>> sourcesOf(TermsVersion version) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (SourceVersionHistory h : history.findByVersionId(version.id)) {
            sources.findById(h.sourceId).ifPresent(s -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("url", s.url);
                m.put("expired", h.supersededAt != null);
                out.add(m);
            });
        }
        return out;
    }

    private static Map<String, Object> snapshot(AnalysisResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", r.status);
        m.put("value", r.value);
        m.put("quote", r.quote);
        m.put("confidence", r.confidence);
        return m;
    }

    private void log(AnalysisResult result, Map<String, Object> before, String reason) {
        CorrectionLog l = new CorrectionLog();
        l.resultId = result.id;
        l.before = before;
        l.after = snapshot(result);
        l.reason = reason;
        logs.save(l);
    }

    private void resolveReports(Long resultId, String status) {
        Instant now = Instant.now();
        for (ErrorReport e : reports.findByResultIdAndStatus(resultId, ErrorReport.Status.PENDING)) {
            e.status = status;
            e.resolvedAt = now;
            reports.save(e);
        }
    }
}
