package tw.consent.service;

/**
 * 業務規則不允許的操作（找不到資料、資料不合規則等）。
 * 服務層不知道 HTTP；由 web 層的 ErrorHandler 轉成對應的狀態碼與 {"detail": "..."}。
 */
public class ServiceException extends RuntimeException {

    public enum Reason {
        /** 找不到資料（404） */
        NOT_FOUND,
        /** 資料不符合業務規則（400） */
        INVALID,
        /** 不允許的操作（403） */
        FORBIDDEN,
        /** 請求格式錯誤（422） */
        UNPROCESSABLE,
        /** 外部服務出錯，例如 AI 服務或原網址（502） */
        UPSTREAM
    }

    private final Reason reason;

    public ServiceException(Reason reason, String detail) {
        super(detail);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public static ServiceException notFound(String detail) {
        return new ServiceException(Reason.NOT_FOUND, detail);
    }

    public static ServiceException invalid(String detail) {
        return new ServiceException(Reason.INVALID, detail);
    }
}
