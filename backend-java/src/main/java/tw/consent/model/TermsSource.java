package tw.consent.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 一個條款網址。網址固定，但內容（版本）可能改變。 */
@Entity
@Table(name = "terms_sources")
public class TermsSource {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(length = 1024, unique = true)
    public String url;

    @Column(name = "website_id")
    public Long websiteId;

    @Column(name = "current_version_id")
    public Long currentVersionId;

    @Column(name = "last_seen")
    public Instant lastSeen = Instant.now();
}
