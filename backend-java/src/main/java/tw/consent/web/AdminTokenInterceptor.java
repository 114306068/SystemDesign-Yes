package tw.consent.web;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tw.consent.config.AppSettings;

/** 管理後台 API 必須帶正確的 X-Admin-Token 標頭。 */
@Component
public class AdminTokenInterceptor implements HandlerInterceptor {

    private final AppSettings settings;

    public AdminTokenInterceptor(AppSettings settings) {
        this.settings = settings;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equals(request.getMethod())) { // 跨來源預檢請求不需要權杖
            return true;
        }
        String token = request.getHeader("X-Admin-Token");
        if (!settings.getAdminToken().equals(token)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "管理員權杖錯誤");
        }
        return true;
    }
}
