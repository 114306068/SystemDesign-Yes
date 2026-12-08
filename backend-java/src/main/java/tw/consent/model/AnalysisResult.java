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

    /** 確定程度（資料表 analysis_results.confidence 存的值） */
    public static final class Confidence {
        /** AI 初判 */
        public static final String AI = "ai";
        /** 規則判斷 */
        public static final String RULES = "rules";
        /** 使用者已確認 */
        public static final String COMMUNITY = "community";
        /** 人工已確認 */
        public static final String CONFIRMED = "confirmed";

        private Confidence() {}
    }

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

    /** 確定程度，見 {@link Confidence} */
    @Column(length = 16)
    public String confidence = Confidence.AI;

    /** 被判定為「無法判斷」時的原因，給管理員看 */
    @Column(length = 255)
    public String note;

    @Column(name = "confirm_votes")
    public int confirmVotes;

    @Column(name = "updated_at")
    public Instant updatedAt = Instant.now();
}
