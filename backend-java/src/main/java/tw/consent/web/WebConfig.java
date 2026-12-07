package tw.consent.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 跨來源設定、管理員權杖檢查，以及示範網站等靜態檔案。
 * 頁面檔案放在 src/main/resources/web，會一起打包進 jar。
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AdminTokenInterceptor adminToken;

    public WebConfig(AdminTokenInterceptor adminToken) {
        this.adminToken = adminToken;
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
        registry.addResourceHandler("/demo/**").addResourceLocations("classpath:/web/demo/");
        // card.js 在建置時從 extension 資料夾複製進來（見 pom.xml），和擴充功能用同一份
        registry.addResourceHandler("/static/**").addResourceLocations("classpath:/web/static/");
    }
}
