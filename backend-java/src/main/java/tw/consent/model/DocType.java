package tw.consent.model;

import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 參考資料（D2）：文件類型，例如交易／退款、個資、共同行銷、會員。 */
@Entity
@Table(name = "doc_types")
public class DocType {
    @Id
    @Column(name = "key", length = 32)
    public String key;

    @Column(length = 64)
    public String name;

    @Convert(converter = JsonConverters.StringList.class)
    @Column(columnDefinition = "TEXT")
    public List<String> keywords = new ArrayList<>();
}
