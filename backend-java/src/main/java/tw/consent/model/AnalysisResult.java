package tw.consent.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/** 某版本 × 某檢查欄位的判斷結果。 */
@Entity
@Table(name = "analysis_results",
        uniqueConstraints = @UniqueConstraint(columnNames = {"version_id", "field_key"}),
        indexes = @Index(columnList = "version_id"))
public class AnalysisResult {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "version_id")
    public Long versionId;

    @Column(name = "field_key", length = 48)
    public String fieldKey;

    /** yes / no / value / not_mentioned / undetermined */
    @Column(length = 16)
    public String status;

    @Column(length = 255)
    public String value;

    @Column(length = 255)
    public String quote;

    @Column(name = "quote_start")
    public Integer quoteStart;

    /** ai：AI 初判；rules：規則判斷；community：使用者已確認；confirmed：人工已確認 */
    @Column(length = 16)
    public String confidence = "ai";

    /** 被判定為「無法判斷」時的原因，給管理員看 */
    @Column(length = 255)
    public String note;

    @Column(name = "confirm_votes")
    public int confirmVotes;

    @Column(name = "updated_at")
    public Instant updatedAt = Instant.now();
}
