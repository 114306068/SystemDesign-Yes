package tw.consent.model;

import java.time.Instant;
import java.util.Map;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/** 每一次人工校正都留下紀錄（合理注意義務的證明）。 */
@Entity
@Table(name = "correction_logs", indexes = @Index(columnList = "result_id"))
public class CorrectionLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "result_id")
    public Long resultId;

    @Convert(converter = JsonConverters.ObjectMap.class)
    @Column(name = "before", columnDefinition = "TEXT")
    public Map<String, Object> before;

    @Convert(converter = JsonConverters.ObjectMap.class)
    @Column(name = "after", columnDefinition = "TEXT")
    public Map<String, Object> after;

    @Column(length = 255)
    public String reason = "";

    @Column(name = "created_at")
    public Instant createdAt = Instant.now();
}
