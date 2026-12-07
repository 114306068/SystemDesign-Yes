package tw.consent.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.BadRequestException;
import com.anthropic.errors.NotFoundException;
import com.anthropic.errors.PermissionDeniedException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;

import tw.consent.analysis.RequirementDetector;
import tw.consent.analysis.RequirementDetector.Requirement;
import tw.consent.model.ConsentItem;
import tw.consent.model.ConsentItemDocument;
import tw.consent.model.TermsSource;
import tw.consent.model.TermsVersion;
import tw.consent.model.Website;
import tw.consent.repo.ConsentItemDocumentRepo;
import tw.consent.repo.ConsentItemRepo;
import tw.consent.repo.TermsSourceRepo;
import tw.consent.repo.TermsVersionRepo;
import tw.consent.repo.WebsiteRepo;
import tw.consent.text.TextUtils;

/**
 * 為一個同意勾選框產生十秒卡片（DFD 1.0 → 2.0 → 3.0），以及條款改版檢查。
 *
 * <p>流程：檢查網站是否支援 → 判斷必要／選擇性同意 → 逐份文件交給 {@link Pipeline} 分析
 * → 記錄同意項目與文件的關係 → 組成卡片。
 */
@Service
public class ConsentCardService {

    private static final Logger log = LoggerFactory.getLogger(ConsentCardService.class);

    /** 擴充功能從勾選框旁連結讀到的一份文件 */
    public record DocumentInput(String url, String title, String text) {}

    /** 使用者同意過的某份條款：網址與當時的內容雜湊值 */
    public record VersionRef(String url, String contentHash) {}

    private final Pipeline pipeline;
    private final CardBuilder cards;
    private final TransactionTemplate tx;
    private final WebsiteRepo websites;
    private final TermsSourceRepo sources;
    private final TermsVersionRepo versions;
    private final ConsentItemRepo consentItems;
    private final ConsentItemDocumentRepo consentItemDocuments;

    public ConsentCardService(Pipeline pipeline, CardBuilder cards, TransactionTemplate tx, WebsiteRepo websites,
                              TermsSourceRepo sources, TermsVersionRepo versions, ConsentItemRepo consentItems,
                              ConsentItemDocumentRepo consentItemDocuments) {
        this.pipeline = pipeline;
        this.cards = cards;
        this.tx = tx;
        this.websites = websites;
        this.sources = sources;
        this.versions = versions;
        this.consentItems = consentItems;
        this.consentItemDocuments = consentItemDocuments;
    }

    /**
     * 分析一個勾選框背後的所有條款。
     * 不在資料庫交易中執行：AI 分析可能要數秒，各步驟各自開交易寫入。
     */
    public Map<String, Object> analyzeConsent(String pageUrl, String consentText, Boolean domRequired,
                                              Map<String, Boolean> domSignals, List<DocumentInput> docs) {
        Website site = tx.execute(s -> pipeline.getOrCreateWebsite(pageUrl));
        if (!site.allowed) {
            throw new ServiceException(ServiceException.Reason.FORBIDDEN, "此網站已設定為不支援自動分析，請直接閱讀原文");
        }

        Requirement req = RequirementDetector.detect(consentText, domRequired, domSignals);
        List<Map<String, Object>> documents = new ArrayList<>();
        for (DocumentInput doc : docs) {
            if (!Pipeline.domainOf(doc.url()).isEmpty() && !siteAllowed(doc.url())) {
                documents.add(CardBuilder.errorCard(doc.url(), doc.title(), "此網站不支援自動分析"));
                continue;
            }
            if (TextUtils.normalize(doc.text()).length() < 20) {
                documents.add(CardBuilder.errorCard(doc.url(), doc.title(), "讀不到條款內容，請直接閱讀原文"));
                continue;
            }
            try {
                documents.add(pipeline.analyzeDocument(doc.url(), doc.title(), doc.text()));
            } catch (RuntimeException err) { // AI 服務出錯（金鑰、額度、網路等）時，不要讓整張卡片失敗
                log.error("分析失敗：{}", doc.url(), err);
                documents.add(CardBuilder.errorCard(doc.url(), doc.title(), analysisErrorMessage(err)));
            }
        }

        // 勾選文字和網頁都沒說明時，從條款內容判斷或推測
        req = inferIfUnknown(req, documents);

        String requirement = req.requirement();
        ConsentItem item = tx.execute(s -> upsertConsentItem(site, consentText, requirement, documents));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("consent_item_id", item != null ? item.id : null);
        putCard(out, req, documents);
        return out;
    }

    /** 網頁版：使用者自己貼上條款文字。AI 出錯時整個請求失敗（只有一份文件）。 */
    public Map<String, Object> analyzePastedText(String title, String text, String consentText) {
        String url = "manual://" + TextUtils.sha256(TextUtils.normalize(text)).substring(0, 16);
        Map<String, Object> card;
        try {
            card = pipeline.analyzeDocument(url, title, text);
        } catch (RuntimeException err) {
            log.error("分析失敗：{}", url, err);
            throw new ServiceException(ServiceException.Reason.UPSTREAM, analysisErrorMessage(err));
        }
        List<Map<String, Object>> documents = List.of(card);
        Requirement req = inferIfUnknown(RequirementDetector.detect(consentText, null, null), documents);
        Map<String, Object> out = new LinkedHashMap<>();
        putCard(out, req, documents);
        return out;
    }

    /** 以雜湊值取得已分析過的卡片 */
    @Transactional(readOnly = true)
    public Map<String, Object> cardByHash(String contentHash) {
        TermsVersion version = versions.findByContentHash(contentHash)
                .orElseThrow(() -> ServiceException.notFound("尚未分析過這份條款"));
        return cards.documentCard(version, "");
    }

    /** 使用者同意過的條款是否已改版；改版的附上新卡片與變更內容。 */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> checkVersions(List<VersionRef> items) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (VersionRef item : items) {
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
                        .ifPresent(old -> entry.put("changes", cards.diffVersions(old, current)));
                entry.put("card", cards.documentCard(current, item.url()));
            }
            out.add(entry);
        }
        return out;
    }

    // ---------- 輔助函式 ----------

    private static Requirement inferIfUnknown(Requirement req, List<Map<String, Object>> documents) {
        if ("unknown".equals(req.requirement())) {
            Requirement guess = RequirementDetector.inferFromDocuments(documents);
            if (guess != null) {
                return guess;
            }
        }
        return req;
    }

    private static void putCard(Map<String, Object> out, Requirement req, List<Map<String, Object>> documents) {
        out.put("requirement", req.requirement());
        out.put("requirement_reason", req.reason());
        out.put("requirement_inferred", req.inferred());
        out.put("documents", documents);
        out.put("overview", CardBuilder.overview(documents));
        out.put("disclaimer", CardBuilder.DISCLAIMER);
    }

    private boolean siteAllowed(String url) {
        return websites.findByDomain(Pipeline.domainOf(url)).map(w -> w.allowed).orElse(true);
    }

    /** 記錄這個勾選框（同意項目），以及它連到哪些條款 */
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
