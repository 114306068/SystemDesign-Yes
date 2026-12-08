package tw.consent.web;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import tw.consent.config.AppSettings;
import tw.consent.service.ConsentCardService;
import tw.consent.service.ConsentCardService.DocumentInput;
import tw.consent.service.ConsentCardService.VersionRef;
import tw.consent.service.ConsentSyncService;
import tw.consent.service.FeedbackService;
import tw.consent.service.Pipeline;
import tw.consent.service.PublicPageFetcher;
import tw.consent.web.Requests.AnalyzeIn;
import tw.consent.web.Requests.ConsentRecordsIn;
import tw.consent.web.Requests.FetchIn;
import tw.consent.web.Requests.ReportIn;
import tw.consent.web.Requests.TryIn;
import tw.consent.web.Requests.VersionCheckIn;
import tw.consent.web.Requests.VoteIn;

/**
 * 給瀏覽器擴充功能與網頁版使用的公開 API。
 * 這裡只負責接收請求、檢查格式、呼叫服務；業務規則都在 service 套件。
 */
@RestController
@RequestMapping("/api")
public class ApiController {

    private final AppSettings settings;
    private final Pipeline pipeline;
    private final ConsentCardService consentCards;
    private final FeedbackService feedback;
    private final ConsentSyncService consentSync;
    private final PublicPageFetcher pageFetcher;

    public ApiController(AppSettings settings, Pipeline pipeline, ConsentCardService consentCards,
                         FeedbackService feedback, ConsentSyncService consentSync,
                         PublicPageFetcher pageFetcher) {
        this.settings = settings;
        this.pipeline = pipeline;
        this.consentCards = consentCards;
        this.feedback = feedback;
        this.consentSync = consentSync;
        this.pageFetcher = pageFetcher;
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
        return consentCards.analyzeConsent(body.pageUrl(), body.consentText(), body.domRequired(),
                body.domSignals(),
                body.documents().stream().map(d -> new DocumentInput(d.url(), d.title(), d.text())).toList());
    }

    /**
     * 擴充功能自己讀不到條款網頁時（例如網站要求先拿暫時 Cookie 才給看），改由後端代讀。
     * 後端每次都用全新的空白 Cookie，不會用到使用者的登入資料；內容只回傳、不儲存。
     */
    @PostMapping("/fetch")
    public Map<String, Object> fetchPage(@Valid @RequestBody FetchIn body) {
        return pageFetcher.fetchAsMap(body.url());
    }

    /** 網頁版：使用者自己貼上條款文字。 */
    @PostMapping("/try")
    public Map<String, Object> tryText(@Valid @RequestBody TryIn body) {
        return consentCards.analyzePastedText(body.title(), body.text(), body.consentText());
    }

    @GetMapping("/cards/{contentHash}")
    public Map<String, Object> cardByHash(@PathVariable String contentHash) {
        return consentCards.cardByHash(contentHash);
    }

    /** 使用者點「原文確實這樣寫」。 */
    @PostMapping("/results/{resultId}/confirm")
    public Map<String, Object> confirmResult(@PathVariable Long resultId, @Valid @RequestBody VoteIn body) {
        return feedback.confirm(resultId, body.deviceId());
    }

    /** 使用者回報分析錯誤，排入管理員審核。 */
    @PostMapping("/results/{resultId}/report")
    public Map<String, Object> reportResult(@PathVariable Long resultId, @Valid @RequestBody ReportIn body) {
        feedback.report(resultId, body.deviceId(), body.message());
        return Map.of("ok", true, "message", "已收到回報，管理員會確認原文後修正。");
    }

    /** 擴充功能每天呼叫一次：使用者同意過的條款是否已改版。 */
    @PostMapping("/versions/check")
    public Map<String, Object> checkVersions(@Valid @RequestBody VersionCheckIn body) {
        return Map.of("items", consentCards.checkVersions(
                body.items().stream().map(i -> new VersionRef(i.url(), i.contentHash())).toList()));
    }

    // ---------- 同意紀錄同步（使用者開啟同步時才會用到） ----------

    @GetMapping("/consents")
    public Map<String, Object> getConsents(@RequestHeader("X-Device-Id") String deviceId) {
        return Map.of("records", consentSync.records(deviceId));
    }

    /** 使用者開啟同步時，上傳本機的同意紀錄（整批覆蓋）。 */
    @PutMapping("/consents")
    public Map<String, Object> putConsents(@RequestHeader("X-Device-Id") String deviceId,
                                           @Valid @RequestBody ConsentRecordsIn body) {
        return Map.of("ok", true, "count", consentSync.replace(deviceId, body.records()));
    }

    @DeleteMapping("/consents")
    public Map<String, Object> deleteConsents(@RequestHeader("X-Device-Id") String deviceId) {
        consentSync.delete(deviceId);
        return Map.of("ok", true);
    }
}
