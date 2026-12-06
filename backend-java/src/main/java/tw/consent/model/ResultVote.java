package tw.consent.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/** 使用者點「原文確實這樣寫」。每個裝置對每個結果只算一次。 */
@Entity
@Table(name = "result_votes", uniqueConstraints = @UniqueConstraint(columnNames = {"result_id", "device_id"}))
public class ResultVote {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "result_id")
    public Long resultId;

    @Column(name = "device_id", length = 64)
    public String deviceId;

    @Column(name = "created_at")
    public Instant createdAt = Instant.now();
}
