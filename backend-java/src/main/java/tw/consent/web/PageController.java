package tw.consent.web;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 頁面：首頁、網頁版（/try）、管理後台（/admin）、示範網站（/demo/）。
 * HTML 檔案放在 src/main/resources/web，會一起打包進 jar。
 */
@RestController
public class PageController {

    private static final MediaType HTML = new MediaType("text", "html", StandardCharsets.UTF_8);

    /** 示範用：模擬「同一網址的條款改版」 */
    private final AtomicInteger railVersion = new AtomicInteger(1);

    /** 讀取 web 資料夾底下的頁面，例如 file("static/index.html") */
    private static ResponseEntity<byte[]> file(String path) {
        try (InputStream in = PageController.class.getResourceAsStream("/web/" + path)) {
            if (in == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "找不到檔案：" + path);
            }
            return ResponseEntity.ok().contentType(HTML).body(in.readAllBytes());
        } catch (IOException e) {
            throw new ApiException(HttpStatus.NOT_FOUND, "找不到檔案：" + path);
        }
    }

    @GetMapping("/")
    public ResponseEntity<byte[]> home() {
        return file("static/index.html");
    }

    @GetMapping("/admin")
    public ResponseEntity<byte[]> adminPage() {
        return file("static/admin.html");
    }

    @GetMapping("/try")
    public ResponseEntity<byte[]> tryPage() {
        return file("static/try.html");
    }

    @GetMapping("/favicon.ico")
    public ResponseEntity<Void> favicon() {
        return ResponseEntity.noContent().build();
    }

    @GetMapping(value = "/robots.txt", produces = "text/plain;charset=UTF-8")
    public String robots() {
        return "User-agent: *\nAllow: /demo/\nDisallow: /admin\n";
    }

    @GetMapping("/demo")
    public ResponseEntity<Void> demoRedirect() {
        return ResponseEntity.status(HttpStatus.TEMPORARY_REDIRECT).header("Location", "/demo/").build();
    }

    @GetMapping("/demo/")
    public ResponseEntity<byte[]> demoIndex() {
        return file("demo/index.html");
    }

    @GetMapping("/demo/terms/rail-refund.html")
    public ResponseEntity<byte[]> demoRailRefund() {
        String name = railVersion.get() == 1 ? "rail-refund.html" : "rail-refund-v2.html";
        ResponseEntity<byte[]> f = file("demo/terms/" + name);
        return ResponseEntity.ok().contentType(HTML).cacheControl(CacheControl.noStore()).body(f.getBody());
    }

    @GetMapping("/demo/api/rail-version")
    public Map<String, Object> getRailVersion() {
        return Map.of("rail_version", railVersion.get());
    }

    @PostMapping("/demo/api/rail-version")
    public Map<String, Object> toggleRailVersion() {
        return Map.of("rail_version", railVersion.updateAndGet(v -> v == 1 ? 2 : 1));
    }
}
