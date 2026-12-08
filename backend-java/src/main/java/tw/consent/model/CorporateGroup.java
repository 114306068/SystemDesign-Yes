package tw.consent.model;

import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 參考資料（D2）：企業集團，用來把共同行銷的分享對象對應到集團。 */
@Entity
@Table(name = "corporate_groups")
public class CorporateGroup {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(length = 128, unique = true)
    public String name;

    @Convert(converter = JsonConverters.StringList.class)
    @Column(columnDefinition = "TEXT")
    public List<String> members = new ArrayList<>();

    @Column(name = "source_url", length = 512)
    public String sourceUrl;

    @Column(length = 255)
    public String note;
}
