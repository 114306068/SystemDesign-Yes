package tw.consent.service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Service;

import tw.consent.text.TextUtils;

/**
 * 即時讀取原網址的條款文字，供管理員校正時核對。只讀一頁、不儲存全文。
 */
@Service
public class SourceFetcher {

    /** 第一次用到時才建立（部分 Windows 環境在啟動時建立會失敗） */
    private HttpClient http;

    public Map<String, Object> fetchText(String url) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw ServiceException.invalid("只能讀取 http(s) 網址");
        }
        String html;
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("User-Agent", "ConsentTenSeconds-Admin/0.1")
                    .GET().build();
            HttpResponse<String> resp = httpClient().send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) {
                throw upstream("HTTP " + resp.statusCode());
            }
            html = resp.body();
        } catch (IOException | IllegalArgumentException e) {
            throw upstream(e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw upstream("已中斷");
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

    private static ServiceException upstream(String why) {
        return new ServiceException(ServiceException.Reason.UPSTREAM, "無法讀取原網址：" + why);
    }

    private synchronized HttpClient httpClient() {
        if (http == null) {
            http = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(10))
                    .build();
        }
        return http;
    }
}
