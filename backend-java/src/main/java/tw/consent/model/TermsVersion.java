package tw.consent.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 條款與分析結果（D1）：一份條款的一個版本。
 * 以「正規化後內容的 SHA-256」識別同一份條款，作為快取鍵；不存全文。
 */
@Entity
@Table(name = "terms_versions")
public class TermsVersion {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "content_hash", length = 64, unique = true)
    public String contentHash;

    @Column(name = "doc_type_key", length = 32)
    public String docTypeKey;

    @Column(length = 255)
    public String title = "";

    /** 每個段落的雜湊值，用來計算改版時變動了幾段 */
    @Convert(converter = JsonConverters.StringList.class)
    @Column(name = "paragraph_hashes", columnDefinition = "TEXT")
    public List<String> paragraphHashes = new ArrayList<>();

    @Column(name = "char_count")
    public int charCount;

    public boolean truncated;

    /** 分析器名稱：rules，或 llm:模型名稱 */
    @Column(length = 64)
    public String analyzer;

    public int hits;

    @Column(name = "created_at")
    public Instant createdAt = Instant.now();
}
