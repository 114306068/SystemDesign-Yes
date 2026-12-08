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
import jakarta.persistence.UniqueConstraint;

/** 同意紀錄（D3）：使用者開啟「同步」時才會上傳。預設同意紀錄只存在瀏覽器本機。 */
@Entity
@Table(name = "consent_record_sync",
        uniqueConstraints = @UniqueConstraint(columnNames = {"device_id", "record_id"}),
        indexes = @Index(columnList = "device_id"))
public class ConsentRecordSync {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "device_id", length = 64)
    public String deviceId;

    @Column(name = "record_id", length = 64)
    public String recordId;

    @Convert(converter = JsonConverters.ObjectMap.class)
    @Column(columnDefinition = "TEXT")
    public Map<String, Object> data;

    @Column(name = "updated_at")
    public Instant updatedAt = Instant.now();
}
