package tw.consent.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/** 錯誤回報（D4）。 */
@Entity
@Table(name = "error_reports", indexes = @Index(columnList = "result_id"))
public class ErrorReport {

    /** 回報的處理狀態（資料表 error_reports.status 存的值） */
    public static final class Status {
        /** 待審核 */
        public static final String PENDING = "pending";
        /** 已校正 */
        public static final String CORRECTED = "corrected";
        /** 回報不成立 */
        public static final String REJECTED = "rejected";

        private Status() {}
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "result_id")
    public Long resultId;

    @Column(name = "device_id", length = 64)
    public String deviceId;

    @Column(columnDefinition = "TEXT")
    public String message = "";

    /** 處理狀態，見 {@link Status} */
    @Column(length = 16)
    public String status = Status.PENDING;

    @Column(name = "created_at")
    public Instant createdAt = Instant.now();

    @Column(name = "resolved_at")
    public Instant resolvedAt;
}
