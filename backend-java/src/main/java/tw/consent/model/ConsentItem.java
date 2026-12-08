package tw.consent.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/** 頁面上的一個同意勾選框。一個勾選框可以綁多份條款文件（見 {@link ConsentItemDocument}）。 */
@Entity
@Table(name = "consent_items", uniqueConstraints = @UniqueConstraint(columnNames = {"website_id", "text_hash"}))
public class ConsentItem {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "website_id")
    public Long websiteId;

    @Column(name = "text_hash", length = 64)
    public String textHash;

    @Column(name = "consent_text", length = 500)
    public String consentText;

    /** required / optional / unknown */
    @Column(length = 16)
    public String requirement = "unknown";

    @Column(name = "seen_count")
    public int seenCount;
}
