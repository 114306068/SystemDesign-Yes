package tw.consent.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** 後端代讀條款網頁：用本機假網站模擬「先發 Cookie 再轉址」的 ASP.NET 網站。 */
class PublicPageFetcherTest {

    static final String TERMS = "<html><head><title>網路訂票同意書</title></head><body>退票須於發車前辦理。</body></html>";

    HttpServer server;
    String base;
    final AtomicInteger hits = new AtomicInteger();
    volatile String robots = null;

    @BeforeEach
    void start() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            // 部分 Windows 環境的暫存資料夾路徑讓 Java 開不了本機連線；
            // 這時跳過需要假網站的測試（可加 -DargLine=-Djdk.net.unixdomain.tmpdir=C:/Users/Public 再跑）
            server = null;
            return;
        }
        // 沒帶 Cookie 就發一個並轉址回同一頁（國光客運訂票網站的寫法）
        server.createContext("/terms.aspx", ex -> {
            hits.incrementAndGet();
            String cookie = ex.getRequestHeaders().getFirst("Cookie");
            if (cookie == null || !cookie.contains("SessionId=abc")) {
                ex.getResponseHeaders().add("Set-Cookie", "SessionId=abc; path=/; HttpOnly");
                ex.getResponseHeaders().add("Location", base + "/terms.aspx");
                ex.sendResponseHeaders(302, -1);
                ex.close();
                return;
            }
            send(ex, 200, "text/html; charset=utf-8", TERMS);
        });
        server.createContext("/loop", ex -> {
            ex.getResponseHeaders().add("Location", base + "/loop");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/file.pdf", ex -> send(ex, 200, "application/pdf", "%PDF-1.4"));
        server.createContext("/robots.txt", ex -> {
            if (robots == null) send(ex, 404, "text/plain", "");
            else send(ex, 200, "text/plain", robots);
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void needServer() {
        assumeTrue(server != null, "這台電腦無法建立本機連線，略過");
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    static void send(HttpExchange ex, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", type);
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        }
        ex.close();
    }

    @Test
    void readsPageThatNeedsTemporaryCookie() {
        needServer();
        PublicPageFetcher.Page page = new PublicPageFetcher(true).fetch(base + "/terms.aspx");
        assertTrue(page.html().contains("退票須於發車前辦理"));
        assertEquals(base + "/terms.aspx", page.finalUrl());
        assertEquals(2, hits.get()); // 第一次拿 Cookie、第二次拿內容
    }

    @Test
    void cookiesAreNotSharedBetweenRequests() {
        needServer();
        PublicPageFetcher fetcher = new PublicPageFetcher(true);
        fetcher.fetch(base + "/terms.aspx");
        fetcher.fetch(base + "/terms.aspx");
        assertEquals(4, hits.get()); // 第二次也要重新拿 Cookie：每次都是空白的 Cookie 盒子
    }

    @Test
    void stopsEndlessRedirects() {
        needServer();
        ServiceException e = assertThrows(ServiceException.class,
                () -> new PublicPageFetcher(true).fetch(base + "/loop"));
        assertEquals(ServiceException.Reason.UPSTREAM, e.reason());
    }

    @Test
    void refusesPdf() {
        needServer();
        ServiceException e = assertThrows(ServiceException.class,
                () -> new PublicPageFetcher(true).fetch(base + "/file.pdf"));
        assertTrue(e.getMessage().contains("PDF"));
    }

    @Test
    void obeysRobotsTxt() {
        needServer();
        robots = "User-agent: *\nDisallow: /terms";
        ServiceException e = assertThrows(ServiceException.class,
                () -> new PublicPageFetcher(true).fetch(base + "/terms.aspx"));
        assertEquals(ServiceException.Reason.FORBIDDEN, e.reason());
        assertEquals(0, hits.get());
    }

    @Test
    void refusesInternalAddressesAndOtherSchemes() {
        PublicPageFetcher fetcher = new PublicPageFetcher();
        for (String url : List.of("http://127.0.0.1:8080/terms.aspx", "http://localhost/", "http://10.0.0.1/",
                "http://169.254.169.254/latest/meta-data/", "file:///etc/passwd", "ftp://example.com/")) {
            ServiceException e = assertThrows(ServiceException.class, () -> fetcher.fetch(url), url);
            assertEquals(ServiceException.Reason.INVALID, e.reason(), url);
        }
        assertEquals(0, hits.get());
    }

    @Test
    void robotsRules() {
        var rules = PublicPageFetcher.parseRobots("""
                User-agent: Googlebot
                Disallow: /

                User-agent: *
                Disallow: /private
                Allow: /private/terms
                Disallow: /*.pdf$
                """);
        assertTrue(PublicPageFetcher.robotsAllows(rules, "/ORD/terms.aspx"));
        assertFalse(PublicPageFetcher.robotsAllows(rules, "/private/x"));
        assertTrue(PublicPageFetcher.robotsAllows(rules, "/private/terms.html"));
        assertFalse(PublicPageFetcher.robotsAllows(rules, "/a/b.pdf"));
        assertTrue(PublicPageFetcher.robotsAllows(rules, "/a/b.pdf?x=1"));
    }
}
