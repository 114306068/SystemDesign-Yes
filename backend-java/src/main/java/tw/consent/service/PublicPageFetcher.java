package tw.consent.service;

import java.io.IOException;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

/**
 * 替擴充功能代讀「公開」的條款網頁。
 *
 * <p>有些網站（例如 ASP.NET 網站）第一次連線會先發一個暫時的 Cookie、再轉址回同一頁，
 * 沒有 Cookie 就一直轉址。擴充功能為了不讀使用者的登入資料，讀取時不帶 Cookie，
 * 因此讀不到這類網頁。這時改由後端代讀：每次請求都用一個全新、空白的 Cookie 盒子，
 * 只裝這個網站當下發的暫時 Cookie，讀完就丟，完全不會碰到使用者的 Cookie。
 *
 * <p>安全限制：只讀 http(s)、遵守 robots.txt、不讀內網位址（避免被當成跳板）、
 * 最多轉址 5 次、最多讀 2 MB、不讀 PDF、不儲存內容。
 */
@Service
public class PublicPageFetcher {

    static final String USER_AGENT = "ConsentTenSeconds/0.1 (+terms summary for users)";
    static final int MAX_REDIRECTS = 5;
    static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final Pattern CHARSET = Pattern.compile("charset=\"?([\\w-]+)", Pattern.CASE_INSENSITIVE);

    /** 測試時用本機假網站，才需要允許內網位址；正式環境一律為 false */
    private final boolean allowPrivateHosts;

    public PublicPageFetcher() {
        this(false);
    }

    PublicPageFetcher(boolean allowPrivateHosts) {
        this.allowPrivateHosts = allowPrivateHosts;
    }

    public record Page(String html, String finalUrl) {}

    public Map<String, Object> fetchAsMap(String url) {
        Page page = fetch(url);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("html", page.html());
        m.put("final_url", page.finalUrl());
        return m;
    }

    public Page fetch(String url) {
        URI uri = parse(url);
        checkHost(uri); // 先擋內網位址，再建立連線
        // 每次都是新的 HttpClient 與空白 Cookie 盒子：不同使用者、不同網站的 Cookie 不會混在一起
        HttpClient http = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .followRedirects(HttpClient.Redirect.NEVER) // 自己處理轉址，才能每一站都檢查是不是內網
                .connectTimeout(TIMEOUT)
                .build();
        if (!robotsAllows(http, uri)) {
            throw new ServiceException(ServiceException.Reason.FORBIDDEN, "此網站不允許自動讀取這份文件");
        }
        try {
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                checkHost(uri);
                HttpResponse<InputStream> resp = http.send(request(uri), HttpResponse.BodyHandlers.ofInputStream());
                int status = resp.statusCode();
                if (status >= 300 && status < 400) {
                    String location = resp.headers().firstValue("Location").orElse(null);
                    resp.body().close();
                    if (location == null) throw upstream("轉址缺少目的地");
                    uri = parse(uri.resolve(location).toString());
                    continue;
                }
                String type = resp.headers().firstValue("Content-Type").orElse("").toLowerCase();
                if (status >= 400) {
                    resp.body().close();
                    throw upstream("HTTP " + status);
                }
                if (type.contains("pdf")) {
                    resp.body().close();
                    throw ServiceException.invalid("PDF 格式的條款目前不支援");
                }
                if (!type.isEmpty() && !type.contains("html") && !type.contains("text/plain")) {
                    resp.body().close();
                    throw ServiceException.invalid("這個連結不是網頁");
                }
                return new Page(readBody(resp.body(), type), uri.toString());
            }
            throw upstream("轉址太多次");
        } catch (IOException e) {
            throw upstream(e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw upstream("已中斷");
        }
    }

    // ---------- robots.txt ----------

    private boolean robotsAllows(HttpClient http, URI uri) {
        try {
            checkHost(uri);
            URI robots = uri.resolve("/robots.txt");
            HttpResponse<InputStream> resp = http.send(request(robots), HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() != 200) {
                resp.body().close();
                return true; // 沒有 robots.txt（或拿不到）就視為允許，與擴充功能一致
            }
            String text = readBody(resp.body(), resp.headers().firstValue("Content-Type").orElse(""));
            String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
            if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
            return robotsAllows(parseRobots(text), path);
        } catch (IOException e) {
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    record RobotsRule(boolean allow, String pattern) {}

    /** 只看適用於所有爬蟲（*）或本工具的規則；與擴充功能 background.js 的 parseRobots 相同 */
    static List<RobotsRule> parseRobots(String text) {
        List<RobotsRule> rules = new ArrayList<>();
        boolean applies = false;
        boolean lastWasAgent = false;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.replaceAll("#.*$", "").trim();
            int idx = line.indexOf(':');
            if (line.isEmpty() || idx < 0) continue;
            String key = line.substring(0, idx).trim().toLowerCase();
            String value = line.substring(idx + 1).trim();
            if (key.equals("user-agent")) {
                boolean match = value.equals("*") || value.toLowerCase().contains("consenttenseconds");
                applies = lastWasAgent ? applies || match : match;
                lastWasAgent = true;
                continue;
            }
            lastWasAgent = false;
            if (applies && (key.equals("disallow") || key.equals("allow")) && !value.isEmpty()) {
                rules.add(new RobotsRule(key.equals("allow"), value));
            }
        }
        return rules;
    }

    /** 最長符合的規則勝出 */
    static boolean robotsAllows(List<RobotsRule> rules, String path) {
        RobotsRule best = null;
        for (RobotsRule r : rules) {
            boolean anchored = r.pattern().endsWith("$");
            String body = anchored ? r.pattern().substring(0, r.pattern().length() - 1) : r.pattern();
            StringBuilder re = new StringBuilder("^");
            for (String part : body.split("\\*", -1)) {
                if (re.length() > 1) re.append(".*");
                re.append(Pattern.quote(part));
            }
            if (anchored) re.append("$");
            if (Pattern.compile(re.toString()).matcher(path).lookingAt()
                    && (best == null || r.pattern().length() > best.pattern().length())) {
                best = r;
            }
        }
        return best == null || best.allow();
    }

    // ---------- 安全檢查與小工具 ----------

    private static URI parse(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw ServiceException.invalid("網址格式錯誤");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https") || uri.getHost() == null) {
            throw ServiceException.invalid("只能讀取 http(s) 網址");
        }
        return uri;
    }

    /** 不讀本機、內網、雲端中繼資料等位址，避免有人透過這個 API 讀到伺服器內部的東西 */
    void checkHost(URI uri) {
        if (allowPrivateHosts) return;
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(uri.getHost());
        } catch (UnknownHostException e) {
            throw upstream("找不到這個網站");
        }
        for (InetAddress a : addresses) {
            if (isPrivate(a)) throw ServiceException.invalid("不能讀取內部網路的網址");
        }
    }

    static boolean isPrivate(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) {
            return true;
        }
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int first = b[0] & 0xff;
            int second = b[1] & 0xff;
            return first == 0 || (first == 100 && second >= 64 && second <= 127); // 0.0.0.0/8、電信級 NAT
        }
        return (b[0] & 0xfe) == 0xfc; // IPv6 內部位址 fc00::/7
    }

    private static HttpRequest request(URI uri) {
        return HttpRequest.newBuilder(uri)
                .timeout(TIMEOUT)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5")
                .header("Accept-Language", "zh-TW,zh;q=0.9,en;q=0.5")
                .GET().build();
    }

    private static String readBody(InputStream in, String contentType) throws IOException {
        byte[] bytes;
        try (in) {
            bytes = in.readNBytes(MAX_BYTES);
        }
        Charset charset = StandardCharsets.UTF_8;
        Matcher m = CHARSET.matcher(contentType);
        if (m.find()) {
            try {
                charset = Charset.forName(m.group(1));
            } catch (IllegalArgumentException ignored) {
                // 不認得的編碼就用 UTF-8
            }
        }
        return new String(bytes, charset);
    }

    private static ServiceException upstream(String why) {
        return new ServiceException(ServiceException.Reason.UPSTREAM, "無法讀取原網址：" + why);
    }
}
