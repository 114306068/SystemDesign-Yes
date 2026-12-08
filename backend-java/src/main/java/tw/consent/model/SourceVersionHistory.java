package tw.consent.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/** 網址與版本的歷史，用來判斷某個版本是否「已過期」。 */
@Entity
@Table(name = "source_version_history", indexes = @Index(columnList = "source_id"))
public class SourceVersionHistory {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "source_id")
    public Long sourceId;

    @Column(name = "version_id")
    public Long versionId;

    @Column(name = "first_seen")
    public Instant firstSeen = Instant.now();

    /** 被新版本取代的時間；null 表示仍是目前版本 */
    @Column(name = "superseded_at")
    public Instant supersededAt;
}
