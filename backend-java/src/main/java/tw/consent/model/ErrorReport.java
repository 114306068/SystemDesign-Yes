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
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "result_id")
    public Long resultId;

    @Column(name = "device_id", length = 64)
    public String deviceId;

    @Column(columnDefinition = "TEXT")
    public String message = "";

    /** pending：待審核；corrected：已校正；rejected：不成立 */
    @Column(length = 16)
    public String status = "pending";

    @Column(name = "created_at")
    public Instant createdAt = Instant.now();

    @Column(name = "resolved_at")
    public Instant resolvedAt;
}
