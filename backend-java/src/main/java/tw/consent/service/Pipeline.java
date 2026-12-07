package tw.consent.service;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import tw.consent.analysis.Analyzer;
import tw.consent.analysis.ClaudeAnalyzer;
import tw.consent.analysis.Classifier;
import tw.consent.analysis.FieldAnswer;
import tw.consent.analysis.FieldSpec;
import tw.consent.analysis.RuleAnalyzer;
import tw.consent.analysis.Verifier;
import tw.consent.analysis.Verifier.Verified;
import tw.consent.config.AppSettings;
import tw.consent.model.AnalysisResult;
import tw.consent.model.DocType;
import tw.consent.model.SourceVersionHistory;
import tw.consent.model.TermsSource;
import tw.consent.model.TermsVersion;
import tw.consent.model.Website;
import tw.consent.repo.AnalysisResultRepo;
import tw.consent.repo.CheckFieldRepo;
import tw.consent.repo.DocTypeRepo;
import tw.consent.repo.SourceVersionHistoryRepo;
import tw.consent.repo.TermsSourceRepo;
import tw.consent.repo.TermsVersionRepo;
import tw.consent.repo.WebsiteRepo;
import tw.consent.text.TextUtils;

/**
 * 分析條款的主流程（對應 DFD 2.0 第 1 層）。
 *
 * <p>2.1 正規化與雜湊 → 2.2 文件分類 → 2.3 查詢快取 → 2.4 分析（AI 或規則）與驗證 → 2.5 儲存結果
 *
 * <p>快取命中時不會呼叫 AI。條款改版時，舊版本標為過期；
 * 已經人工確認的欄位，如果引文在新版仍一字不差地存在，就沿用確認結果。
 *
 * <p>AI 分析在資料庫交易「之外」進行，等 AI 回來才一次寫入，
 * 避免 AI 回應的幾秒鐘內鎖住 SQLite。分析失敗時資料庫完全不會被改動。
 *
 * <p>分析完成後的卡片格式由 {@link CardBuilder} 產生。
 */
@Service
public class Pipeline {

    private final AppSettings settings;
    private final RuleAnalyzer rules = new RuleAnalyzer();
    private volatile Analyzer ai;

    private final CardBuilder cards;
    private final TransactionTemplate tx;
    private final WebsiteRepo websites;
    private final TermsSourceRepo sources;
    private final TermsVersionRepo versions;
    private final AnalysisResultRepo results;
    private final SourceVersionHistoryRepo history;
    private final DocTypeRepo docTypes;
    private final CheckFieldRepo checkFields;

    public Pipeline(AppSettings settings, CardBuilder cards, TransactionTemplate tx, WebsiteRepo websites,
                    TermsSourceRepo sources, TermsVersionRepo versions, AnalysisResultRepo results,
                    SourceVersionHistoryRepo history, DocTypeRepo docTypes, CheckFieldRepo checkFields) {
        this.settings = settings;
        this.cards = cards;
        this.tx = tx;
        this.websites = websites;
        this.sources = sources;
        this.versions = versions;
        this.results = results;
        this.history = history;
        this.docTypes = docTypes;
        this.checkFields = checkFields;
        this.ai = defaultAi(settings);
    }

    /** 有設定 ANTHROPIC_API_KEY 才使用 AI 分析，否則只用規則式分析。 */
    public static Analyzer defaultAi(AppSettings settings) {
        if (!settings.hasApiKey()) {
            return null;
        }
        return new ClaudeAnalyzer(settings.getAnthropicApiKey(), settings.getAnthropicModel(),
                settings.getAnthropicEffort());
    }

    public Analyzer getAi() {
        return ai;
    }

    /** 換掉 AI 分析器（測試用；傳 null 表示只用規則式分析）。 */
    public void setAi(Analyzer ai) {
        this.ai = ai;
    }

    public String analyzerName() {
        Analyzer a = ai;
        return a != null ? a.name() : "rules";
    }

    // ---------- 共用工具 ----------

    public static String domainOf(String url) {
        try {
            String host = URI.create(url.strip()).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    public Website getOrCreateWebsite(String url) {
        String domain = domainOf(url);
        String d = domain.isEmpty() ? "unknown" : domain;
        return websites.findByDomain(d).orElseGet(() -> {
            Website w = new Website();
            w.domain = d;
            return websites.save(w);
        });
    }

    public List<FieldSpec> fieldSpecs(String docTypeKey) {
        return checkFields.findByDocTypeKeyAndEnabledTrueOrderBySortOrder(docTypeKey).stream()
                .map(c -> new FieldSpec(c.key, c.label, c.question, c.kind, c.numeric))
                .toList();
    }

    // ---------- 2.4 分析與驗證 ----------

    /** 分析結果與使用的分析器名稱 */
    record Analysis(List<Verified> answers, String analyzerName) {}

    /** 請 AI 分析數次（同時發出，不必排隊等），逐一驗證後取共識。 */
    public static List<FieldAnswer> runAiConsensus(Analyzer ai, String text, String docTypeKey, String docTypeName,
                                                   List<FieldSpec> fields, List<FieldAnswer> ruleAnswers,
                                                   AppSettings settings) {
        int limit = settings.getMaxQuoteChars();
        int n = Math.max(1, settings.getConsensusRuns());
        String truncated = text.substring(0, Math.min(text.length(), settings.getMaxAnalysisChars()));

        java.util.concurrent.Callable<List<FieldAnswer>> oneRun = () -> {
            List<FieldAnswer> raw = ai.analyze(truncated, docTypeKey, docTypeName, fields);
            List<FieldAnswer> verified = new ArrayList<>();
            for (int i = 0; i < fields.size(); i++) {
                verified.add(Verifier.verify(raw.get(i), fields.get(i), text, limit, ruleAnswers.get(i)).answer());
            }
            return verified;
        };

        List<List<FieldAnswer>> runs = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<List<FieldAnswer>>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(oneRun));
            }
            for (Future<List<FieldAnswer>> f : futures) {
                runs.add(f.get());
            }
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }

        List<FieldAnswer> verifiedRules = new ArrayList<>();
        for (int i = 0; i < fields.size(); i++) {
            verifiedRules.add(Verifier.verify(ruleAnswers.get(i), fields.get(i), text, limit).answer());
        }
        return Verifier.consensus(runs, fields, text, verifiedRules);
    }

    private Analysis analyze(String text, DocType docType, List<FieldSpec> fields) {
        List<FieldAnswer> ruleAnswers = rules.analyze(text, docType.key, docType.name, fields);
        int limit = settings.getMaxQuoteChars();
        Analyzer currentAi = ai;

        if (currentAi == null) {
            List<Verified> verified = new ArrayList<>();
            for (int i = 0; i < fields.size(); i++) {
                verified.add(Verifier.verify(ruleAnswers.get(i), fields.get(i), text, limit));
            }
            return new Analysis(verified, "rules");
        }

        List<FieldAnswer> agreed = runAiConsensus(currentAi, text, docType.key, docType.name, fields, ruleAnswers,
                settings);
        // 重新定位共識答案的引文位置
        List<Verified> out = new ArrayList<>();
        for (FieldAnswer a : agreed) {
            TextUtils.Span span = a.quote() != null ? TextUtils.locate(a.quote(), text) : null;
            out.add(new Verified(a, span != null ? span.start() : null));
        }
        return new Analysis(out, currentAi.name());
    }

    // ---------- 主流程 ----------

    public Map<String, Object> analyzeDocument(String url, String title, String rawText) {
        String text = TextUtils.normalize(rawText); // 2.1
        String hash = TextUtils.contentHash(text);
        boolean cacheHit = versions.findByContentHash(hash).isPresent(); // 2.3 查快取

        // 2.2、2.4：快取沒有命中才分析（可能要等 AI 數秒，所以不在資料庫交易中進行）
        String docTypeKey = null;
        Analysis analysis = null;
        if (!cacheHit) {
            docTypeKey = Classifier.classify(title, text);
            DocType docType = docTypes.findById(docTypeKey).orElseThrow();
            analysis = analyze(text, docType, fieldSpecs(docTypeKey));
        }
        String finalDocTypeKey = docTypeKey;
        Analysis finalAnalysis = analysis;

        // 2.5 儲存結果，並更新網址與版本的關係
        return tx.execute(status -> {
            Website site = getOrCreateWebsite(url);
            TermsSource source = sources.findByUrl(url).orElseGet(() -> {
                TermsSource s = new TermsSource();
                s.url = url;
                s.websiteId = site.id;
                return s;
            });
            source.lastSeen = Instant.now();
            source = sources.save(source);

            TermsVersion previous = source.currentVersionId != null
                    ? versions.findById(source.currentVersionId).orElse(null) : null;

            // 同一份條款可能剛好同時被別人分析完，所以寫入前再查一次
            TermsVersion version = versions.findByContentHash(hash).orElse(null);
            if (version == null && finalAnalysis != null) {
                version = saveNewVersion(hash, finalDocTypeKey, title, text, finalAnalysis, previous);
            }
            if (version == null) {
                throw new IllegalStateException("找不到條款版本：" + hash);
            }
            version.hits += 1;
            versions.save(version);

            // 同一網址出現新雜湊值 = 條款改版
            if (!version.id.equals(source.currentVersionId)) {
                if (source.currentVersionId != null) {
                    for (SourceVersionHistory h : history.findBySourceIdAndVersionIdAndSupersededAtIsNull(
                            source.id, source.currentVersionId)) {
                        h.supersededAt = Instant.now();
                        history.save(h);
                    }
                }
                SourceVersionHistory h = new SourceVersionHistory();
                h.sourceId = source.id;
                h.versionId = version.id;
                history.save(h);
                source.currentVersionId = version.id;
                sources.save(source);
            }

            Map<String, Object> card = cards.documentCard(version, url);
            card.put("cache_hit", cacheHit);
            if (previous != null && !previous.id.equals(version.id)) {
                card.put("changed_from_previous", cards.diffVersions(previous, version));
            }
            return card;
        });
    }

    private TermsVersion saveNewVersion(String hash, String docTypeKey, String title, String text, Analysis analysis,
                                        TermsVersion previous) {
        TermsVersion v = new TermsVersion();
        v.contentHash = hash;
        v.docTypeKey = docTypeKey;
        String t = title == null ? "" : title;
        v.title = t.length() > 255 ? t.substring(0, 255) : t;
        v.paragraphHashes = new ArrayList<>(TextUtils.paragraphHashes(text));
        v.charCount = text.length();
        v.truncated = !"rules".equals(analysis.analyzerName()) && text.length() > settings.getMaxAnalysisChars();
        v.analyzer = analysis.analyzerName();
        v = versions.save(v);

        Map<String, AnalysisResult> carried = previous != null ? carryOverConfirmed(previous, text) : Map.of();
        for (Verified item : analysis.answers()) {
            FieldAnswer answer = item.answer();
            AnalysisResult r = new AnalysisResult();
            r.versionId = v.id;
            r.fieldKey = answer.key();
            AnalysisResult old = carried.get(answer.key());
            if (old != null) {
                r.status = old.status;
                r.value = old.value;
                r.quote = old.quote;
                r.quoteStart = TextUtils.locate(old.quote, text).start();
                r.confidence = "confirmed";
                r.note = "沿用上一版的人工確認（引文未變動）";
            } else {
                r.status = answer.status();
                r.value = answer.value();
                r.quote = answer.quote();
                r.quoteStart = item.quoteStart();
                r.confidence = "rules".equals(analysis.analyzerName()) ? "rules" : "ai";
                r.note = answer.note();
            }
            results.save(r);
        }
        return v;
    }

    private Map<String, AnalysisResult> carryOverConfirmed(TermsVersion previous, String text) {
        Map<String, AnalysisResult> carried = new HashMap<>();
        for (AnalysisResult r : results.findByVersionId(previous.id)) {
            if ("confirmed".equals(r.confidence) && r.quote != null && TextUtils.locate(r.quote, text) != null) {
                carried.put(r.fieldKey, r);
            }
        }
        return carried;
    }
}
