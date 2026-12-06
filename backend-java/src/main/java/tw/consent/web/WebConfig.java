package tw.consent.web;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import tw.consent.config.AppSettings;

/** 跨來源設定、管理員權杖檢查，以及示範網站等靜態檔案。 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AdminTokenInterceptor adminToken;
    private final Path webDir;

    public WebConfig(AdminTokenInterceptor adminToken, AppSettings settings) {
        this.adminToken = adminToken;
        this.webDir = resolveDir(settings.getWebDir(), "backend/app");
    }

    /**
     * 頁面檔案和 Python 版共用（backend/app 底下的 static、demo）。
     * 預設從 backend-java 資料夾啟動；從專案根目錄啟動時也找得到。
     */
    static Path resolveDir(String configured, String fromRepoRoot) {
        for (String candidate : List.of(configured, fromRepoRoot)) {
            Path p = Path.of(candidate).toAbsolutePath().normalize();
            if (Files.isDirectory(p)) {
                return p;
            }
        }
        return Path.of(configured).toAbsolutePath().normalize();
    }

    public Path webDir() {
        return webDir;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // 擴充功能從各網站的頁面呼叫 API，因此允許跨來源請求；API 不使用 Cookie
        registry.addMapping("/**").allowedOrigins("*").allowedMethods("*").allowedHeaders("*");
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(adminToken).addPathPatterns("/admin/api/**");
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/demo/**").addResourceLocations(webDir.resolve("demo").toUri().toString());
        registry.addResourceHandler("/static/**").addResourceLocations(webDir.resolve("static").toUri().toString());
    }
}
