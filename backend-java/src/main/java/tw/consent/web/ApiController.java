package tw.consent.web;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.BadRequestException;
import com.anthropic.errors.NotFoundException;
import com.anthropic.errors.PermissionDeniedException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;

import jakarta.validation.Valid;
import tw.consent.analysis.RequirementDetector;
import tw.consent.analysis.RequirementDetector.Requirement;
import tw.consent.config.AppSettings;
import tw.consent.model.AnalysisResult;
import tw.consent.model.ConsentItem;
import tw.consent.model.ConsentItemDocument;
import tw.consent.model.ConsentRecordSync;
import tw.consent.model.ErrorReport;
import tw.consent.model.ResultVote;
import tw.consent.model.TermsSource;
import tw.consent.model.TermsVersion;
import tw.consent.model.Website;
import tw.consent.repo.AnalysisResultRepo;
import tw.consent.repo.ConsentItemDocumentRepo;
import tw.consent.repo.ConsentItemRepo;
import tw.consent.repo.ConsentRecordSyncRepo;
import tw.consent.repo.ErrorReportRepo;
import tw.consent.repo.ResultVoteRepo;
import tw.consent.repo.TermsSourceRepo;
import tw.consent.repo.TermsVersionRepo;
import tw.consent.repo.WebsiteRepo;
import tw.consent.service.Pipeline;
import tw.consent.text.TextUtils;
import tw.consent.web.Requests.AnalyzeIn;
import tw.consent.web.Requests.ConsentRecordsIn;
import tw.consent.web.Requests.DocumentIn;
import tw.consent.web.Requests.ReportIn;
import tw.consent.web.Requests.TryIn;
import tw.consent.web.Requests.VersionCheckIn;
import tw.consent.web.Requests.VersionCheckItem;
import tw.consent.web.Requests.VoteIn;

/** 給瀏覽器擴充功能與網頁版使用的公開 API。 */
@RestController
@RequestMapping("/api")
public class ApiController {

    private static final Logger log = LoggerFactory.getLogger(ApiController.class);
    static final String DISCLAIMER = "本卡片只摘錄條款內容，不構成法律意見，一切以條款原文為準。";

    private final AppSettings settings;
    private final Pipeline pipeline;
    private final TransactionTemplate tx;
    private final WebsiteRepo websites;
    private final TermsSourceRepo sources;
    private final TermsVersionRepo versions;
    private final AnalysisResultRepo results;
    private final ResultVoteRepo votes;
    private final ErrorReportRepo reports;
    private final ConsentItemRepo consentItems;
    private final ConsentItemDocumentRepo consentItemDocuments;
    private final ConsentRecordSyncRepo consentRecords;

    public ApiController(AppSettings settings, Pipeline pipeline, TransactionTemplate tx, WebsiteRepo websites,
                         TermsSourceRepo sources, TermsVersionRepo versions, AnalysisResultRepo results,
                         ResultVoteRepo votes, ErrorReportRepo reports, ConsentItemRepo consentItems,
                         ConsentItemDocumentRepo consentItemDocuments, ConsentRecordSyncRepo consentRecords) {
        this.settings = settings;
        this.pipeline = pipeline;
        this.tx = tx;
        this.websites = websites;
        this.sources = sources;
        this.versions = versions;
        this.results = results;
        this.votes = votes;
        this.reports = reports;
        this.consentItems = consentItems;
        this.consentItemDocuments = consentItemDocuments;
        this.consentRecords = consentRecords;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", true);
        m.put("analyzer", pipeline.analyzerName());
        m.put("consensus_runs", pipeline.getAi() != null ? settings.getConsensusRuns() : 1);
        return m;
    }

    /** DFD 1.0 → 2.0 → 3.0：分析一個勾選框背後的所有條款，回傳十秒卡片。 */
    @PostMapping("/analyze")
    public Map<String, Object> analyze(@Valid @RequestBody AnalyzeIn body) {
        Website site = tx.execute(s -> pipeline.getOrCreateWebsite(body.pageUrl()));
        if (!site.allowed) {
            throw new ApiException(HttpStatus.FORBIDDEN, "此網站已設定為不支援自動分析，請直接閱讀原文");
        }

        Requirement req = RequirementDetector.detect(body.consentText(), body.domRequired(), body.domSignals());
        List<Map<String, Object>> documents = new ArrayList<>();
        for (DocumentIn doc : body.documents()) {
            if (!Pipeline.domainOf(doc.url()).isEmpty() && !siteAllowed(doc.url())) {
                documents.add(errorDoc(doc, "此網站不支援自動分析"));
                continue;
            }
            if (TextUtils.normalize(doc.text()).length() < 20) {
                documents.add(errorDoc(doc, "讀不到條款內容，請直接閱讀原文"));
                continue;
            }
            try {
                documents.add(pipeline.analyzeDocument(doc.url(), doc.title(), doc.text()));
            } catch (RuntimeException err) { // AI 服務出錯（金鑰、額度、網路等）時，不要讓整張卡片失敗
                log.error("分析失敗：{}", doc.url(), err);
                documents.add(errorDoc(doc, analysisErrorMessage(err)));
            }
        }

        // 勾選文字和網頁都沒說明時，從條款內容判斷或推測
        if ("unknown".equals(req.requirement())) {
            Requirement guess = RequirementDetector.inferFromDocuments(documents);
            if (guess != null) {
                req = guess;
            }
        }

        String requirement = req.requirement();
        ConsentItem item = tx.execute(s -> upsertConsentItem(site, body.consentText(), requirement, documents));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("consent_item_id", item != null ? item.id : null);
        out.put("requirement", req.requirement());
        out.put("requirement_reason", req.reason());
        out.put("requirement_inferred", req.inferred());
        out.put("documents", documents);
        out.put("overview", overview(documents));
        out.put("disclaimer", DISCLAIMER);
        return out;
    }

    /** 網頁版：使用者自己貼上條款文字。 */
    @PostMapping("/try")
    public Map<String, Object> tryText(@Valid @RequestBody TryIn body) {
        String url = "manual://" + TextUtils.sha256(TextUtils.normalize(body.text())).substring(0, 16);
        Map<String, Object> card;
        try {
            card = pipeline.analyzeDocument(url, body.title(), body.text());
        } catch (RuntimeException err) {
            log.error("分析失敗：{}", url, err);
            throw new ApiException(HttpStatus.BAD_GATEWAY, analysisErrorMessage(err));
        }
        Requirement req = RequirementDetector.detect(body.consentText(), null, null);
        if ("unknown".equals(req.requirement())) {
            Requirement guess = RequirementDetector.inferFromDocuments(List.of(card));
            if (guess != null) {
                req = guess;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("requirement", req.requirement());
        out.put("requirement_reason", req.reason());
        out.put("requirement_inferred", req.inferred());
        out.put("documents", List.of(card));
        out.put("overview", overview(List.of(card)));
        out.put("disclaimer", DISCLAIMER);
        return out;
    }

    @GetMapping("/cards/{contentHash}")
    @Transactional(readOnly = true)
    public Map<String, Object> cardByHash(@PathVariable String contentHash) {
        TermsVersion version = versions.findByContentHash(contentHash)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "尚未分析過這份條款"));
        return pipeline.documentCard(version, "");
    }

    /** 使用者點「原文確實這樣寫」。 */
    @PostMapping("/results/{resultId}/confirm")
    @Transactional
    public Map<String, Object> confirmResult(@PathVariable Long resultId, @Valid @RequestBody VoteIn body) {
        AnalysisResult result = findResult(resultId);
        if (!votes.existsByResultIdAndDeviceId(resultId, body.deviceId())) {
            ResultVote v = new ResultVote();
            v.resultId = resultId;
            v.deviceId = body.deviceId();
            votes.save(v);
            result.confirmVotes += 1;
            long pending = reports.countByResultIdAndStatus(resultId, "pending");
            if (("ai".equals(result.confidence) || "rules".equals(result.confidence))
                    && !"undetermined".equals(result.status)
                    && result.confirmVotes >= settings.getCommunityConfirmThreshold()
                    && pending == 0) {
                result.confidence = "community";
            }
            results.save(result);
        }
        return pipeline.resultToMap(result);
    }

    /** 使用者回報分析錯誤，排入管理員審核。 */
    @PostMapping("/results/{resultId}/report")
    @Transactional
    public Map<String, Object> reportResult(@PathVariable Long resultId, @Valid @RequestBody ReportIn body) {
        AnalysisResult result = findResult(resultId);
        ErrorReport r = new ErrorReport();
        r.resultId = resultId;
        r.deviceId = body.deviceId();
        r.message = body.message();
        reports.save(r);
        // 有人回報的結果，不再顯示為「使用者已確認」
        if ("community".equals(result.confidence)) {
            result.confidence = "ai";
            results.save(result);
        }
        return Map.of("ok", true, "message", "已收到回報，管理員會確認原文後修正。");
    }

    /** 擴充功能每天呼叫一次：使用者同意過的條款是否已改版。 */
    @PostMapping("/versions/check")
    @Transactional(readOnly = true)
    public Map<String, Object> checkVersions(@Valid @RequestBody VersionCheckIn body) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (VersionCheckItem item : body.items()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("url", item.url());
            entry.put("content_hash", item.contentHash());
            TermsSource source = sources.findByUrl(item.url()).orElse(null);
            TermsVersion current = source == null || source.currentVersionId == null ? null
                    : versions.findById(source.currentVersionId).orElse(null);
            if (current == null) {
                entry.put("known", false);
                out.add(entry);
                continue;
            }
            boolean isCurrent = current.contentHash.equals(item.contentHash());
            entry.put("known", true);
            entry.put("current", isCurrent);
            entry.put("current_hash", current.contentHash);
            if (!isCurrent) {
                versions.findByContentHash(item.contentHash())
                        .ifPresent(old -> entry.put("changes", pipeline.diffVersions(old, current)));
                entry.put("card", pipeline.documentCard(current, item.url()));
            }
            out.add(entry);
        }
        return Map.of("items", out);
    }

    // ---------- 同意紀錄同步（使用者開啟同步時才會用到） ----------

    @GetMapping("/consents")
    @Transactional(readOnly = true)
    public Map<String, Object> getConsents(@RequestHeader("X-Device-Id") String deviceId) {
        checkDeviceId(deviceId);
        return Map.of("records", consentRecords.findByDeviceIdOrderById(deviceId).stream().map(r -> r.data).toList());
    }

    /** 使用者開啟同步時，上傳本機的同意紀錄（整批覆蓋）。 */
    @PutMapping("/consents")
    @Transactional
    public Map<String, Object> putConsents(@RequestHeader("X-Device-Id") String deviceId,
                                           @Valid @RequestBody ConsentRecordsIn body) {
        checkDeviceId(deviceId);
        consentRecords.deleteByDeviceId(deviceId);
        for (Map<String, Object> rec : body.records()) {
            String rid = String.valueOf(rec.getOrDefault("id", ""));
            rid = rid.length() > 64 ? rid.substring(0, 64) : rid;
            if (!rid.isEmpty()) {
                ConsentRecordSync s = new ConsentRecordSync();
                s.deviceId = deviceId;
                s.recordId = rid;
                s.data = rec;
                consentRecords.save(s);
            }
        }
        return Map.of("ok", true, "count", body.records().size());
    }

    @DeleteMapping("/consents")
    @Transactional
    public Map<String, Object> deleteConsents(@RequestHeader("X-Device-Id") String deviceId) {
        checkDeviceId(deviceId);
        consentRecords.deleteByDeviceId(deviceId);
        return Map.of("ok", true);
    }

    // ---------- 輔助函式 ----------

    private static void checkDeviceId(String deviceId) {
        if (deviceId == null || deviceId.length() < 8 || deviceId.length() > 64) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "X-Device-Id 長度須為 8 到 64 個字");
        }
    }

    private AnalysisResult findResult(Long id) {
        return results.findById(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "找不到這筆結果"));
    }

    private boolean siteAllowed(String url) {
        return websites.findByDomain(Pipeline.domainOf(url)).map(w -> w.allowed).orElse(true);
    }

    private static Map<String, Object> errorDoc(DocumentIn doc, String error) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("url", doc.url());
        m.put("title", doc.title());
        m.put("error", error);
        return m;
    }

    private ConsentItem upsertConsentItem(Website site, String consentText, String requirement,
                                          List<Map<String, Object>> documents) {
        if (consentText == null || consentText.isEmpty()) {
            return null;
        }
        String textHash = TextUtils.sha256(TextUtils.normalize(consentText));
        ConsentItem item = consentItems.findByWebsiteIdAndTextHash(site.id, textHash).orElseGet(() -> {
            ConsentItem c = new ConsentItem();
            c.websiteId = site.id;
            c.textHash = textHash;
            c.consentText = consentText.length() > 500 ? consentText.substring(0, 500) : consentText;
            return c;
        });
        item.requirement = requirement;
        item.seenCount += 1;
        item = consentItems.save(item);
        for (Map<String, Object> d : documents) {
            if (d.containsKey("error")) {
                continue;
            }
            TermsSource source = sources.findByUrl((String) d.get("url")).orElse(null);
            if (source != null
                    && !consentItemDocuments.existsById(new ConsentItemDocument.Key(item.id, source.id))) {
                consentItemDocuments.save(new ConsentItemDocument(item.id, source.id));
            }
        }
        return item;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> overview(List<Map<String, Object>> documents) {
        java.util.Set<String> partners = new java.util.HashSet<>();
        java.util.TreeSet<String> groupNames = new java.util.TreeSet<>();
        for (Map<String, Object> d : documents) {
            for (Map<String, Object> f : (List<Map<String, Object>>) d.getOrDefault("fields", List.of())) {
                Object value = f.get("value");
                if ("partners".equals(f.get("key")) && value instanceof String v && !v.isEmpty()
                        && "value".equals(f.get("status"))) {
                    for (String p : v.split("、")) {
                        if (!p.isEmpty()) {
                            partners.add(p);
                        }
                    }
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

    /** 把 AI 服務的錯誤翻成使用者看得懂的說明（後端視窗會印出完整錯誤）。 */
    static String analysisErrorMessage(Throwable err) {
        if (err instanceof UnauthorizedException) {
            return "AI 分析失敗：API 金鑰無效，請檢查 ANTHROPIC_API_KEY";
        }
        if (err instanceof PermissionDeniedException) {
            return "AI 分析失敗：這組 API 金鑰沒有使用權限";
        }
        if (err instanceof NotFoundException) {
            return "AI 分析失敗：找不到指定的模型，請檢查 ANTHROPIC_MODEL";
        }
        if (err instanceof RateLimitException) {
            return "AI 分析失敗：請求太頻繁，請稍後再試";
        }
        if (err instanceof AnthropicIoException) {
            return "AI 分析失敗：連不上 AI 服務，請檢查網路";
        }
        if (err instanceof BadRequestException) {
            if (String.valueOf(err.getMessage()).toLowerCase().contains("credit")) {
                return "AI 分析失敗：API 帳戶額度不足，請到 Anthropic Console 儲值";
            }
            return "AI 分析失敗：請求格式錯誤（" + TextUtils.shorten(err.getMessage(), 120) + "）";
        }
        if (err instanceof AnthropicServiceException e) {
            return "AI 分析失敗：AI 服務暫時無法使用（" + e.statusCode() + "），請稍後再試";
        }
        String msg = err.getMessage();
        return "AI 分析失敗：" + (msg == null || msg.isEmpty() ? err.getClass().getSimpleName()
                : msg.substring(0, Math.min(msg.length(), 120)));
    }
}
