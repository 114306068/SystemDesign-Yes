package tw.consent.web;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import tw.consent.config.AppSettings;
import tw.consent.model.AnalysisResult;
import tw.consent.model.CheckField;
import tw.consent.model.CorporateGroup;
import tw.consent.model.CorrectionLog;
import tw.consent.model.DocType;
import tw.consent.model.ErrorReport;
import tw.consent.model.SourceVersionHistory;
import tw.consent.model.TermsVersion;
import tw.consent.model.Website;
import tw.consent.repo.AnalysisResultRepo;
import tw.consent.repo.CheckFieldRepo;
import tw.consent.repo.CorporateGroupRepo;
import tw.consent.repo.CorrectionLogRepo;
import tw.consent.repo.DocTypeRepo;
import tw.consent.repo.ErrorReportRepo;
import tw.consent.repo.SourceVersionHistoryRepo;
import tw.consent.repo.TermsSourceRepo;
import tw.consent.repo.TermsVersionRepo;
import tw.consent.repo.WebsiteRepo;
import tw.consent.service.Pipeline;
import tw.consent.text.TextUtils;
import tw.consent.web.Requests.CorrectIn;
import tw.consent.web.Requests.FieldToggleIn;
import tw.consent.web.Requests.GroupIn;
import tw.consent.web.Requests.WebsiteIn;

/**
 * 管理後台 API：審核回報、校正結果、維護參考資料。
 * 每個請求都要帶 X-Admin-Token 標頭（由 {@link AdminTokenInterceptor} 檢查）。
 */
@RestController
@RequestMapping("/admin/api")
public class AdminController {

    private final AppSettings settings;
    private final Pipeline pipeline;
    private final TermsVersionRepo versions;
    private final TermsSourceRepo sources;
    private final AnalysisResultRepo results;
    private final ErrorReportRepo reports;
    private final CorrectionLogRepo logs;
    private final SourceVersionHistoryRepo history;
    private final DocTypeRepo docTypes;
    private final CheckFieldRepo checkFields;
    private final CorporateGroupRepo groups;
    private final WebsiteRepo websites;
    /** 讀取原網址用；第一次用到時才建立 */
    private HttpClient http;

    public AdminController(AppSettings settings, Pipeline pipeline, TermsVersionRepo versions,
                           TermsSourceRepo sources, AnalysisResultRepo results, ErrorReportRepo reports,
                           CorrectionLogRepo logs, SourceVersionHistoryRepo history, DocTypeRepo docTypes,
                           CheckFieldRepo checkFields, CorporateGroupRepo groups, WebsiteRepo websites) {
        this.settings = settings;
        this.pipeline = pipeline;
        this.versions = versions;
        this.sources = sources;
        this.results = results;
        this.reports = reports;
        this.logs = logs;
        this.history = history;
        this.docTypes = docTypes;
        this.checkFields = checkFields;
        this.groups = groups;
        this.websites = websites;
    }

    @GetMapping("/stats")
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
        m.put("undetermined", results.countByStatus("undetermined"));
        m.put("pending_reports", reports.countByStatus("pending"));
        m.put("by_confidence", byConfidence);
        m.put("analyzer", pipeline.analyzerName());
        return m;
    }

    /** 待審核清單：有人回報的、或系統判斷不確定的欄位，依回報數與熱門程度排序。 */
    @GetMapping("/queue")
    @Transactional(readOnly = true)
    public Map<String, Object> queue() {
        Set<Long> pendingIds = reports.findByStatus("pending").stream().map(r -> r.resultId)
                .collect(Collectors.toSet());
        List<Map<String, Object>> out = new ArrayList<>();
        for (AnalysisResult r : results.findReviewQueue(pendingIds.isEmpty() ? Set.of(-1L) : pendingIds)) {
            TermsVersion v = versions.findById(r.versionId).orElseThrow();
            Map<String, Object> item = pipeline.resultToMap(r);
            item.put("note", r.note);
            item.put("doc_title", v.title);
            item.put("version_hits", v.hits);
            item.put("sources", sourcesOf(v));
            List<Map<String, Object>> rs = new ArrayList<>();
            for (ErrorReport e : reports.findByResultIdAndStatus(r.id, "pending")) {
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
        return Map.of("items", out);
    }

    @GetMapping("/versions")
    @Transactional(readOnly = true)
    public Map<String, Object> versionList() {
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
            for (AnalysisResult r : pipeline.sortedResults(v)) {
                Map<String, Object> f = pipeline.resultToMap(r);
                f.put("note", r.note);
                fields.add(f);
            }
            m.put("fields", fields);
            out.add(m);
        }
        return Map.of("items", out);
    }

    /** 即時讀取原網址的條款文字供管理員核對。只讀一頁、不儲存。 */
    @GetMapping("/sources/text")
    public Map<String, Object> sourceText(@RequestParam String url) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "只能讀取 http(s) 網址");
        }
        String html;
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("User-Agent", "ConsentTenSeconds-Admin/0.1")
                    .GET().build();
            HttpResponse<String> resp = httpClient().send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "無法讀取原網址：HTTP " + resp.statusCode());
            }
            html = resp.body();
        } catch (IOException | IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "無法讀取原網址：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.BAD_GATEWAY, "無法讀取原網址：已中斷");
        }
        TextUtils.HtmlText parsed = TextUtils.htmlToText(html);
        String text = TextUtils.normalize(parsed.text());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("url", url);
        m.put("title", parsed.title());
        m.put("text", text);
        m.put("content_hash", TextUtils.sha256(text));
        return m;
    }

    @PostMapping("/results/{resultId}/correct")
    @Transactional
    public Map<String, Object> correct(@PathVariable Long resultId, @Valid @RequestBody CorrectIn body) {
        AnalysisResult result = findResult(resultId);
        Integer quoteStart = null;
        if (Set.of("yes", "no", "value").contains(body.status())) {
            if (body.quote() == null || body.quote().isEmpty()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "是／否／數值的判斷必須附上原文引文");
            }
            if (body.sourceText() != null && !body.sourceText().isEmpty()) {
                TextUtils.Span span = TextUtils.locate(body.quote(), TextUtils.normalize(body.sourceText()));
                if (span == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "引文不在原網址的條款文字中，請確認後再送出");
                }
                quoteStart = span.start();
            }
        }
        Map<String, Object> before = snapshot(result);
        result.status = body.status();
        result.value = "value".equals(body.status()) ? body.value() : null;
        String q = body.quote();
        result.quote = q == null || q.isEmpty() ? null : q.substring(0, Math.min(q.length(), settings.getMaxQuoteChars()));
        result.quoteStart = quoteStart;
        result.confidence = "confirmed";
        result.note = null;
        result.updatedAt = Instant.now();
        results.save(result);
        log(result, before, body.reason().isEmpty() ? "人工校正" : body.reason());
        resolveReports(result.id, "corrected");
        return pipeline.resultToMap(result);
    }

    /** 原判斷正確：標為人工已確認，並把待處理的回報結案為不成立。 */
    @PostMapping("/results/{resultId}/approve")
    @Transactional
    public Map<String, Object> approve(@PathVariable Long resultId) {
        AnalysisResult result = findResult(resultId);
        if ("undetermined".equals(result.status)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "「無法判斷」的欄位請用校正功能填入正確答案");
        }
        Map<String, Object> before = snapshot(result);
        result.confidence = "confirmed";
        results.save(result);
        log(result, before, "確認原判斷正確");
        resolveReports(result.id, "rejected");
        return pipeline.resultToMap(result);
    }

    @GetMapping("/results/{resultId}/logs")
    @Transactional(readOnly = true)
    public Map<String, Object> resultLogs(@PathVariable Long resultId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CorrectionLog l : logs.findByResultIdOrderById(resultId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("before", l.before);
            m.put("after", l.after);
            m.put("reason", l.reason);
            m.put("created_at", l.createdAt.toString());
            out.add(m);
        }
        return Map.of("items", out);
    }

    @GetMapping("/reference")
    @Transactional(readOnly = true)
    public Map<String, Object> reference() {
        List<Map<String, Object>> types = new ArrayList<>();
        for (DocType t : docTypes.findAll()) {
            List<Map<String, Object>> fields = new ArrayList<>();
            for (CheckField f : checkFields.findByDocTypeKeyOrderBySortOrder(t.key)) {
                Map<String, Object> fm = new LinkedHashMap<>();
                fm.put("key", f.key);
                fm.put("label", f.label);
                fm.put("question", f.question);
                fm.put("kind", f.kind);
                fm.put("numeric", f.numeric);
                fm.put("enabled", f.enabled);
                fields.add(fm);
            }
            Map<String, Object> tm = new LinkedHashMap<>();
            tm.put("key", t.key);
            tm.put("name", t.name);
            tm.put("fields", fields);
            types.add(tm);
        }
        List<Map<String, Object>> groupList = new ArrayList<>();
        for (CorporateGroup g : groups.findAll()) {
            Map<String, Object> gm = new LinkedHashMap<>();
            gm.put("id", g.id);
            gm.put("name", g.name);
            gm.put("members", g.members);
            gm.put("source_url", g.sourceUrl);
            gm.put("note", g.note);
            groupList.add(gm);
        }
        List<Map<String, Object>> siteList = new ArrayList<>();
        for (Website w : websites.findAll()) {
            Map<String, Object> wm = new LinkedHashMap<>();
            wm.put("domain", w.domain);
            wm.put("allowed", w.allowed);
            siteList.add(wm);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("doc_types", types);
        m.put("groups", groupList);
        m.put("websites", siteList);
        return m;
    }

    /** 準確率不夠的欄位可以先關閉，新分析就不會產生這個欄位。 */
    @PutMapping("/fields/{key}")
    @Transactional
    public Map<String, Object> toggleField(@PathVariable String key, @Valid @RequestBody FieldToggleIn body) {
        CheckField field = checkFields.findById(key)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "找不到這個欄位"));
        field.enabled = body.enabled();
        checkFields.save(field);
        return Map.of("key", key, "enabled", field.enabled);
    }

    @PostMapping("/groups")
    @Transactional
    public Map<String, Object> upsertGroup(@Valid @RequestBody GroupIn body) {
        CorporateGroup group = groups.findByName(body.name()).orElseGet(() -> {
            CorporateGroup g = new CorporateGroup();
            g.name = body.name();
            return g;
        });
        group.members = body.members().stream().map(String::strip).filter(m -> !m.isEmpty())
                .collect(Collectors.toCollection(ArrayList::new));
        group.sourceUrl = body.sourceUrl();
        group.note = body.note();
        group = groups.save(group);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", group.id);
        m.put("name", group.name);
        m.put("members", group.members);
        return m;
    }

    /** 網站明確禁止自動化存取時，設為不支援。 */
    @PutMapping("/websites/{domain}")
    @Transactional
    public Map<String, Object> website(@PathVariable String domain, @Valid @RequestBody WebsiteIn body) {
        Website site = websites.findByDomain(domain).orElseGet(() -> {
            Website w = new Website();
            w.domain = domain;
            return w;
        });
        site.allowed = body.allowed();
        websites.save(site);
        return Map.of("domain", domain, "allowed", site.allowed);
    }

    // ---------- 輔助函式 ----------

    private synchronized HttpClient httpClient() {
        if (http == null) {
            http = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(10))
                    .build();
        }
        return http;
    }

    private AnalysisResult findResult(Long id) {
        return results.findById(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "找不到這筆結果"));
    }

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
        for (ErrorReport e : reports.findByResultIdAndStatus(resultId, "pending")) {
            e.status = status;
            e.resolvedAt = now;
            reports.save(e);
        }
    }
}
