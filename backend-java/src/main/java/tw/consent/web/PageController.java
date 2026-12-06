package tw.consent.web;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import tw.consent.config.AppSettings;

/**
 * 頁面：首頁、網頁版（/try）、管理後台（/admin）、示範網站（/demo/）。
 * HTML 檔案與 Python 版共用，放在 backend/app 底下。
 */
@RestController
public class PageController {

    private static final MediaType HTML = new MediaType("text", "html", StandardCharsets.UTF_8);
    private static final MediaType JS = new MediaType("text", "javascript", StandardCharsets.UTF_8);

    private final Path webDir;
    private final Path extensionDir;
    /** 示範用：模擬「同一網址的條款改版」 */
    private final AtomicInteger railVersion = new AtomicInteger(1);

    public PageController(WebConfig web, AppSettings settings) {
        this.webDir = web.webDir();
        this.extensionDir = WebConfig.resolveDir(settings.getExtensionDir(), "extension");
    }

    private static ResponseEntity<byte[]> file(Path path, MediaType type) {
        try {
            return ResponseEntity.ok().contentType(type).body(Files.readAllBytes(path));
        } catch (IOException e) {
            throw new ApiException(HttpStatus.NOT_FOUND, "找不到檔案：" + path.getFileName());
        }
    }

    @GetMapping("/")
    public ResponseEntity<byte[]> home() {
        return file(webDir.resolve("static/index.html"), HTML);
    }

    @GetMapping("/admin")
    public ResponseEntity<byte[]> adminPage() {
        return file(webDir.resolve("static/admin.html"), HTML);
    }

    @GetMapping("/try")
    public ResponseEntity<byte[]> tryPage() {
        return file(webDir.resolve("static/try.html"), HTML);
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
        return file(webDir.resolve("demo/index.html"), HTML);
    }

    @GetMapping("/demo/terms/rail-refund.html")
    public ResponseEntity<byte[]> demoRailRefund() {
        String name = railVersion.get() == 1 ? "rail-refund.html" : "rail-refund-v2.html";
        ResponseEntity<byte[]> f = file(webDir.resolve("demo/terms").resolve(name), HTML);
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

    /** 卡片繪製程式與擴充功能共用同一份檔案 */
    @GetMapping("/static/card.js")
    public ResponseEntity<byte[]> cardJs() {
        return file(extensionDir.resolve("card.js"), JS);
    }
}
