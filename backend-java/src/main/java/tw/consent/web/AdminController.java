package tw.consent.web;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import tw.consent.model.CorporateGroup;
import tw.consent.service.ReferenceService;
import tw.consent.service.ReviewService;
import tw.consent.service.SourceFetcher;
import tw.consent.web.Requests.CorrectIn;
import tw.consent.web.Requests.FieldToggleIn;
import tw.consent.web.Requests.GroupIn;
import tw.consent.web.Requests.WebsiteIn;

/**
 * 管理後台 API：審核回報、校正結果、維護參考資料。
 * 每個請求都要帶 X-Admin-Token 標頭（由 {@link AdminTokenInterceptor} 檢查）。
 * 這裡只負責接收請求、檢查格式、呼叫服務；業務規則都在 service 套件。
 */
@RestController
@RequestMapping("/admin/api")
public class AdminController {

    private final ReviewService review;
    private final ReferenceService reference;
    private final SourceFetcher sourceFetcher;

    public AdminController(ReviewService review, ReferenceService reference, SourceFetcher sourceFetcher) {
        this.review = review;
        this.reference = reference;
        this.sourceFetcher = sourceFetcher;
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        return review.stats();
    }

    /** 待審核清單：有人回報的、或系統判斷不確定的欄位，依回報數與熱門程度排序。 */
    @GetMapping("/queue")
    public Map<String, Object> queue() {
        return Map.of("items", review.queue());
    }

    @GetMapping("/versions")
    public Map<String, Object> versionList() {
        return Map.of("items", review.versionList());
    }

    /** 即時讀取原網址的條款文字供管理員核對。只讀一頁、不儲存。 */
    @GetMapping("/sources/text")
    public Map<String, Object> sourceText(@RequestParam String url) {
        return sourceFetcher.fetchText(url);
    }

    @PostMapping("/results/{resultId}/correct")
    public Map<String, Object> correct(@PathVariable Long resultId, @Valid @RequestBody CorrectIn body) {
        return review.correct(resultId, body.status(), body.value(), body.quote(), body.reason(), body.sourceText());
    }

    /** 原判斷正確：標為人工已確認，並把待處理的回報結案為不成立。 */
    @PostMapping("/results/{resultId}/approve")
    public Map<String, Object> approve(@PathVariable Long resultId) {
        return review.approve(resultId);
    }

    @GetMapping("/results/{resultId}/logs")
    public Map<String, Object> resultLogs(@PathVariable Long resultId) {
        return Map.of("items", review.correctionLogs(resultId));
    }

    @GetMapping("/reference")
    public Map<String, Object> reference() {
        return reference.all();
    }

    /** 準確率不夠的欄位可以先關閉，新分析就不會產生這個欄位。 */
    @PutMapping("/fields/{key}")
    public Map<String, Object> toggleField(@PathVariable String key, @Valid @RequestBody FieldToggleIn body) {
        return Map.of("key", key, "enabled", reference.setFieldEnabled(key, body.enabled()));
    }

    @PostMapping("/groups")
    public Map<String, Object> upsertGroup(@Valid @RequestBody GroupIn body) {
        CorporateGroup group = reference.saveGroup(body.name(), body.members(), body.sourceUrl(), body.note());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", group.id);
        m.put("name", group.name);
        m.put("members", group.members);
        return m;
    }

    /** 網站明確禁止自動化存取時，設為不支援。 */
    @PutMapping("/websites/{domain}")
    public Map<String, Object> website(@PathVariable String domain, @Valid @RequestBody WebsiteIn body) {
        return Map.of("domain", domain, "allowed", reference.setWebsiteAllowed(domain, body.allowed()));
    }
}
