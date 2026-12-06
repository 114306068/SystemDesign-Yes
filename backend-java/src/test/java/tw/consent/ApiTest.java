package tw.consent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import tw.consent.analysis.Analyzer;
import tw.consent.analysis.FieldAnswer;
import tw.consent.analysis.FieldSpec;
import tw.consent.config.AppSettings;
import tw.consent.model.TermsVersion;
import tw.consent.repo.TermsVersionRepo;
import tw.consent.service.Pipeline;
import tw.consent.service.ReferenceData;
import tw.consent.text.TextUtils;
import tw.consent.tools.Evaluate;

/** API 端到端測試（對應 Python 版 tests/test_api.py）。每個測試開始前清空資料庫。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApiTest {

    static final String RAIL_CONSENT = "我已明確了解線上購票交易及取消/退票注意事項及個人資料保護政策，並且同意遵守所有規定。";
    static final String ADMIN = "test-token";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired Pipeline pipeline;
    @Autowired AppSettings settings;
    @Autowired ReferenceData referenceData;
    @Autowired TermsVersionRepo versions;
    @Autowired List<org.springframework.data.jpa.repository.JpaRepository<?, ?>> repositories;

    @BeforeEach
    void resetDatabase() {
        repositories.forEach(org.springframework.data.repository.CrudRepository::deleteAll);
        referenceData.seed();
        pipeline.setAi(null);
        settings.setConsensusRuns(2);
    }

    // ---------- 輔助函式 ----------

    static Map<String, Object> demoDoc(String name) throws Exception {
        String html = Files.readString(Evaluate.backendDir().resolve("app/demo/terms").resolve(name),
                StandardCharsets.UTF_8);
        TextUtils.HtmlText t = TextUtils.htmlToText(html);
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("url", "https://demo.example/terms/" + name);
        doc.put("title", t.title());
        doc.put("text", t.text());
        return doc;
    }

    record Resp(int status, Map<String, Object> body, String text) {}

    Resp call(MockHttpServletRequestBuilder req, Object body, String... headers) throws Exception {
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        }
        for (int i = 0; i + 1 < headers.length; i += 2) {
            req.header(headers[i], headers[i + 1]);
        }
        MvcResult r = mvc.perform(req).andReturn();
        String text = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
        Map<String, Object> parsed = text.startsWith("{")
                ? json.readValue(text, new TypeReference<Map<String, Object>>() {}) : Map.of();
        return new Resp(r.getResponse().getStatus(), parsed, text);
    }

    Map<String, Object> analyze(List<Map<String, Object>> docs) throws Exception {
        return analyze(docs, RAIL_CONSENT, true);
    }

    Map<String, Object> analyze(List<Map<String, Object>> docs, String consent, boolean domRequired) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("page_url", "https://demo.example/rail.html");
        body.put("consent_text", consent);
        body.put("dom_required", domRequired);
        body.put("documents", docs);
        Resp r = call(post("/api/analyze"), body);
        assertEquals(200, r.status(), r.text());
        return r.body();
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> docs(Map<String, Object> data) {
        return (List<Map<String, Object>>) data.get("documents");
    }

    static Map<String, Object> firstDoc(Map<String, Object> data) {
        return docs(data).get(0);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> field(Map<String, Object> card, String key) {
        return ((List<Map<String, Object>>) card.get("fields")).stream()
                .filter(f -> key.equals(f.get("key"))).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> items(Map<String, Object> body) {
        return (List<Map<String, Object>>) body.get("items");
    }

    static Map<String, Object> with(Map<String, Object> doc, String key, Object value) {
        Map<String, Object> copy = new LinkedHashMap<>(doc);
        copy.put(key, value);
        return copy;
    }

    /** 測試用的 AI：依序回傳預先寫好的答案，用來測試驗證與共識機制。 */
    static class FakeAI implements Analyzer {
        final List<Map<String, FieldAnswer>> runs;
        final AtomicInteger calls = new AtomicInteger();

        FakeAI(List<Map<String, FieldAnswer>> runs) {
            this.runs = runs;
        }

        @Override
        public String name() {
            return "llm:fake";
        }

        @Override
        public List<FieldAnswer> analyze(String text, String docType, String docTypeName, List<FieldSpec> fields) {
            int call = calls.getAndIncrement(); // 多次分析會同時發出
            Map<String, FieldAnswer> answers = runs.get(Math.min(call, runs.size() - 1));
            List<FieldAnswer> out = new ArrayList<>();
            for (FieldSpec f : fields) {
                FieldAnswer a = answers.get(f.key());
                out.add(a == null ? new FieldAnswer(f.key(), "not_mentioned")
                        : new FieldAnswer(f.key(), a.status(), a.value(), a.quote()));
            }
            return out;
        }
    }

    static Map<String, FieldAnswer> fee(String status, String value, String quote) {
        return Map.of("cancel_fee", new FieldAnswer("cancel_fee", status, value, quote));
    }

    static final Map<String, FieldAnswer> GOOD_FEE = fee("value", "新臺幣20元", "每張車票酌收手續費新臺幣20元");

    // ---------- 測試 ----------

    @Test
    void railCardTwoDocuments() throws Exception {
        Map<String, Object> data = analyze(List.of(demoDoc("rail-refund.html"), demoDoc("rail-privacy.html")));
        assertEquals("required", data.get("requirement"));
        Map<String, Object> refund = docs(data).get(0);
        Map<String, Object> privacy = docs(data).get(1);
        assertEquals("transaction", refund.get("doc_type"));
        assertEquals("新臺幣20元", field(refund, "cancel_fee").get("value"));
        assertEquals("出發前30分鐘", field(refund, "cancel_deadline").get("value"));
        assertEquals("privacy", privacy.get("doc_type"));
        assertEquals("no", field(privacy, "cross_border").get("status"));
        // 每個有答案的欄位都附原文引文
        for (Map<String, Object> doc : docs(data)) {
            for (Object o : (List<?>) doc.get("fields")) {
                Map<?, ?> f = (Map<?, ?>) o;
                if (List.of("yes", "no", "value").contains(f.get("status"))) {
                    String quote = (String) f.get("quote");
                    assertTrue(quote != null && !quote.isEmpty() && quote.length() <= 80);
                }
            }
        }
    }

    @Test
    void fullTextIsNotStored() throws Exception {
        analyze(List.of(demoDoc("rail-refund.html")));
        List<TermsVersion> all = versions.findAll();
        assertEquals(1, all.size());
        TermsVersion v = all.get(0);
        String stored = String.join(" ", String.valueOf(v.title), String.valueOf(v.paragraphHashes),
                String.valueOf(v.contentHash), String.valueOf(v.analyzer));
        assertFalse(stored.contains("列車出發前30分鐘內或列車出發後"));
    }

    @Test
    void cacheHitDoesNotCallAi() throws Exception {
        FakeAI ai = new FakeAI(List.of(GOOD_FEE));
        pipeline.setAi(ai);
        Map<String, Object> first = analyze(List.of(demoDoc("rail-refund.html")));
        assertEquals(2, ai.calls.get()); // 兩次分析取共識
        assertEquals(false, firstDoc(first).get("cache_hit"));
        Map<String, Object> second = analyze(List.of(demoDoc("rail-refund.html")));
        assertEquals(2, ai.calls.get()); // 快取命中，不再呼叫 AI
        assertEquals(true, firstDoc(second).get("cache_hit"));
        assertEquals("ai", field(firstDoc(second), "cancel_fee").get("confidence"));
    }

    @Test
    void aiMissedOnceButAnswerIsGroundedAndMatchesRules() throws Exception {
        // 第二次漏看，但第一次的答案引文對得上原文、也和規則抓到的 20 元一致：採用，不必標成無法判斷
        pipeline.setAi(new FakeAI(List.of(GOOD_FEE, fee("not_mentioned", null, null))));
        Map<String, Object> f = field(firstDoc(analyze(List.of(demoDoc("rail-refund.html")))), "cancel_fee");
        assertEquals("value", f.get("status"));
        assertTrue(((String) f.get("value")).contains("20"));
    }

    @Test
    void aiConflictingAnswersStillUndetermined() throws Exception {
        // 兩次給出不同的金額，規則也無法印證其中之一：仍然標成無法判斷
        pipeline.setAi(new FakeAI(List.of(fee("value", "30分鐘", "列車出發前30分鐘"), fee("value", "1日", "1日"))));
        Map<String, Object> data = analyze(List.of(demoDoc("rail-refund.html")));
        assertEquals("undetermined", field(firstDoc(data), "cancel_fee").get("status"));
    }

    @Test
    void consensusRunsAreSentConcurrently() throws Exception {
        FakeAI slow = new FakeAI(List.of(GOOD_FEE)) {
            @Override
            public List<FieldAnswer> analyze(String text, String docType, String docTypeName,
                                             List<FieldSpec> fields) {
                try {
                    Thread.sleep(400);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return super.analyze(text, docType, docTypeName, fields);
            }
        };
        pipeline.setAi(slow);
        settings.setConsensusRuns(3);
        long start = System.nanoTime();
        analyze(List.of(demoDoc("rail-refund.html")));
        assertEquals(3, slow.calls.get());
        assertTrue((System.nanoTime() - start) / 1e9 < 1.0); // 排隊跑要 1.2 秒以上
    }

    @Test
    void aiHallucinatedQuoteIsHidden() throws Exception {
        pipeline.setAi(new FakeAI(List.of(fee("value", "新臺幣15元", "退票手續費每張新臺幣15元"))));
        settings.setConsensusRuns(1);
        Map<String, Object> f = field(firstDoc(analyze(List.of(demoDoc("rail-refund.html")))), "cancel_fee");
        assertEquals("undetermined", f.get("status"));
        assertNull(f.get("value"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void jointMarketingIsOptionalAndListsPartners() throws Exception {
        String consent = "我同意子公司間共同行銷及交互運用客戶資料同意條款（選擇性同意，不同意不影響信用卡申請）。";
        Map<String, Object> data = analyze(List.of(demoDoc("bank-joint-marketing.html")), consent, false);
        assertEquals("optional", data.get("requirement"));
        Map<String, Object> jm = firstDoc(data);
        Map<String, Object> partners = field(jm, "partners");
        assertEquals(5, partners.get("count"));
        assertFalse(((String) partners.get("value")).contains("示範商業銀行股份有限公司")); // 提供資料的銀行本身不算分享對象
        List<Map<String, Object>> groups = (List<Map<String, Object>>) partners.get("groups");
        assertTrue(((String) groups.get(0).get("name")).startsWith("示範金融控股"));
        assertEquals("yes", field(jm, "can_refuse").get("status"));
        assertTrue(((String) field(jm, "withdraw_method").get("value")).contains("0800"));
        assertEquals(5, ((Map<String, Object>) data.get("overview")).get("partner_count"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void versionChangeDetectionAndDiff() throws Exception {
        Map<String, Object> v1 = demoDoc("rail-refund.html");
        String v1Hash = (String) firstDoc(analyze(List.of(v1))).get("content_hash");

        Map<String, Object> v2 = with(demoDoc("rail-refund-v2.html"), "url", v1.get("url")); // 同一網址、內容改版
        Map<String, Object> diff = (Map<String, Object>) firstDoc(analyze(List.of(v2))).get("changed_from_previous");
        Map<String, Map<String, Object>> changed = new HashMap<>();
        for (Map<String, Object> c : (List<Map<String, Object>>) diff.get("changed_fields")) {
            changed.put((String) c.get("key"), c);
        }
        assertEquals("新臺幣20元", changed.get("cancel_fee").get("before"));
        assertEquals("新臺幣30元", changed.get("cancel_fee").get("after"));
        assertTrue(changed.containsKey("cancel_deadline"));

        Map<String, Object> check = call(post("/api/versions/check"),
                Map.of("items", List.of(Map.of("url", v1.get("url"), "content_hash", v1Hash)))).body();
        Map<String, Object> item = items(check).get(0);
        assertEquals(true, item.get("known"));
        assertEquals(false, item.get("current"));
        List<Map<String, Object>> changes = (List<Map<String, Object>>)
                ((Map<String, Object>) item.get("changes")).get("changed_fields");
        assertTrue(changes.stream().anyMatch(c -> "cancel_fee".equals(c.get("key"))));
    }

    @Test
    void onlyDateChangeIsSameVersion() throws Exception {
        Map<String, Object> v1 = demoDoc("rail-refund.html");
        Map<String, Object> first = firstDoc(analyze(List.of(v1)));
        Map<String, Object> changedDate = with(v1, "text",
                ((String) v1.get("text")).replace("2026年10月1日", "2026年11月30日"));
        Map<String, Object> second = firstDoc(analyze(List.of(changedDate)));
        assertEquals(first.get("content_hash"), second.get("content_hash"));
        assertEquals(true, second.get("cache_hit"));
    }

    @Test
    void votesPromoteToCommunity() throws Exception {
        Object rid = field(firstDoc(analyze(List.of(demoDoc("rail-refund.html")))), "cancel_fee").get("result_id");
        Map<String, Object> r = null;
        for (int i = 0; i < 3; i++) {
            r = call(post("/api/results/" + rid + "/confirm"), Map.of("device_id", String.format("device-%04d", i)))
                    .body();
        }
        assertEquals("community", r.get("confidence"));
        // 同一裝置重複投票不重複計算
        r = call(post("/api/results/" + rid + "/confirm"), Map.of("device_id", "device-0000")).body();
        assertEquals(3, r.get("confirm_votes"));
    }

    @Test
    void reportThenAdminCorrectAndLog() throws Exception {
        Object rid = field(firstDoc(analyze(List.of(demoDoc("rail-refund.html")))), "cancel_exceptions")
                .get("result_id");
        call(post("/api/results/" + rid + "/report"), Map.of("message", "應該寫清楚是颱風警報期間"));

        List<Map<String, Object>> queue = items(call(get("/admin/api/queue"), null, "X-Admin-Token", ADMIN).body());
        assertTrue(queue.stream().anyMatch(i -> rid.equals(i.get("result_id")) && !((List<?>) i.get("reports")).isEmpty()));

        String sourceText = (String) demoDoc("rail-refund.html").get("text");
        Resp bad = call(post("/admin/api/results/" + rid + "/correct"), Map.of("status", "value", "value", "颱風免收",
                "quote", "這句話原文沒有", "source_text", sourceText), "X-Admin-Token", ADMIN);
        assertEquals(400, bad.status()); // 引文不在原文中，拒絕校正

        Resp ok = call(post("/admin/api/results/" + rid + "/correct"), Map.of(
                "status", "value", "value", "颱風、地震致停駛或颱風警報期間未搭乘，一年內退票免手續費",
                "quote", "因颱風、地震等天然災害致列車停駛", "reason", "使用者回報", "source_text", sourceText),
                "X-Admin-Token", ADMIN);
        assertEquals(200, ok.status(), ok.text());
        assertEquals("confirmed", ok.body().get("confidence"));

        List<Map<String, Object>> logs = items(call(get("/admin/api/results/" + rid + "/logs"), null,
                "X-Admin-Token", ADMIN).body());
        assertEquals("使用者回報", logs.get(0).get("reason"));
        queue = items(call(get("/admin/api/queue"), null, "X-Admin-Token", ADMIN).body());
        assertTrue(queue.stream().noneMatch(i -> rid.equals(i.get("result_id"))));
    }

    @Test
    void confirmedFieldCarriesOverToNewVersion() throws Exception {
        Map<String, Object> v1 = demoDoc("rail-refund.html");
        Object rid = field(firstDoc(analyze(List.of(v1))), "cancel_exceptions").get("result_id");
        assertEquals(200, call(post("/admin/api/results/" + rid + "/approve"), null, "X-Admin-Token", ADMIN).status());

        Map<String, Object> v2 = with(demoDoc("rail-refund-v2.html"), "url", v1.get("url"));
        Map<String, Object> card = firstDoc(analyze(List.of(v2)));
        assertEquals("confirmed", field(card, "cancel_exceptions").get("confidence")); // 例外條款一字未改，沿用確認
        assertNotEquals("confirmed", field(card, "cancel_fee").get("confidence"));
    }

    @Test
    void adminRequiresToken() throws Exception {
        assertEquals(401, call(get("/admin/api/stats"), null).status());
        assertEquals(401, call(get("/admin/api/stats"), null, "X-Admin-Token", "wrong").status());
        assertEquals(200, call(get("/admin/api/stats"), null, "X-Admin-Token", ADMIN).status());
    }

    @Test
    void blockedWebsite() throws Exception {
        call(put("/admin/api/websites/blocked.example"), Map.of("allowed", false), "X-Admin-Token", ADMIN);
        Resp r = call(post("/api/analyze"), Map.of("page_url", "https://blocked.example/x", "documents", List.of()));
        assertEquals(403, r.status());
    }

    @Test
    @SuppressWarnings("unchecked")
    void disabledFieldNotProduced() throws Exception {
        call(put("/admin/api/fields/cancel_exceptions"), Map.of("enabled", false), "X-Admin-Token", ADMIN);
        Map<String, Object> card = firstDoc(analyze(List.of(demoDoc("rail-refund.html"))));
        assertTrue(((List<Map<String, Object>>) card.get("fields")).stream()
                .noneMatch(f -> "cancel_exceptions".equals(f.get("key"))));
    }

    @Test
    void consentSyncRoundtrip() throws Exception {
        List<Map<String, Object>> records = List.of(Map.of("id", "r1", "site", "demo.example", "status", "confirmed"));
        assertEquals(1, call(put("/api/consents"), Map.of("records", records), "X-Device-Id", "device-abcdef")
                .body().get("count"));
        assertEquals(records, call(get("/api/consents"), null, "X-Device-Id", "device-abcdef").body().get("records"));
        assertEquals(List.of(), call(get("/api/consents"), null, "X-Device-Id", "other-device").body().get("records"));
        call(delete("/api/consents"), null, "X-Device-Id", "device-abcdef");
        assertEquals(List.of(), call(get("/api/consents"), null, "X-Device-Id", "device-abcdef").body().get("records"));
        assertEquals(422, call(get("/api/consents"), null).status()); // 沒有裝置代號
    }

    @Test
    void tryEndpoint() throws Exception {
        Map<String, Object> doc = demoDoc("shop-membership.html");
        Map<String, Object> data = call(post("/api/try"), Map.of("title", doc.get("title"), "text", doc.get("text")))
                .body();
        assertEquals("yes", field(firstDoc(data), "auto_renew").get("status"));
    }

    @Test
    void pagesAndDemoVersionToggle() throws Exception {
        for (String path : List.of("/", "/try", "/admin", "/demo/", "/demo/rail.html", "/static/card.js",
                "/static/site.css", "/robots.txt")) {
            assertEquals(200, call(get(path), null).status(), path);
        }
        assertTrue(call(get("/demo/terms/rail-refund.html"), null).text().contains("30分鐘"));
        call(post("/demo/api/rail-version"), null);
        assertTrue(call(get("/demo/terms/rail-refund.html"), null).text().contains("1小時"));
        call(post("/demo/api/rail-version"), null); // 切回第一版，不影響其他測試
    }

    @Test
    void aiFailureShowsErrorInsteadOf500() throws Exception {
        pipeline.setAi(new Analyzer() {
            @Override
            public String name() {
                return "llm:broken";
            }

            @Override
            public List<FieldAnswer> analyze(String text, String docType, String docTypeName,
                                             List<FieldSpec> fields) {
                throw new IllegalStateException("模擬的 AI 錯誤");
            }
        });
        settings.setConsensusRuns(1);
        Map<String, Object> doc = firstDoc(analyze(List.of(demoDoc("rail-refund.html"))));
        assertTrue(((String) doc.get("error")).contains("AI 分析失敗"));
        // 失敗的結果不能被快取，修好之後要能重新分析
        assertEquals(0, versions.count());
    }

    @Test
    void validationErrorsUseDetailField() throws Exception {
        Resp r = call(post("/api/try"), Map.of("text", "太短"));
        assertEquals(422, r.status());
        assertTrue(r.body().containsKey("detail"));
    }
}
