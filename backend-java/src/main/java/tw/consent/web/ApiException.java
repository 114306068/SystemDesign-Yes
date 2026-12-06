package tw.consent.web;

import org.springframework.http.HttpStatus;

/** 回傳給前端的錯誤，格式與 Python 版（FastAPI）相同：{"detail": "..."} */
public class ApiException extends RuntimeException {
    private final HttpStatus status;

    public ApiException(HttpStatus status, String detail) {
        super(detail);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
