package tw.consent.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 參考資料（D2）：各文件類型的檢查欄位，也就是十秒卡片要回答的問題。 */
@Entity
@Table(name = "check_fields")
public class CheckField {
    @Id
    @Column(name = "key", length = 48)
    public String key;

    @Column(name = "doc_type_key", length = 32)
    public String docTypeKey;

    @Column(length = 64)
    public String label;

    @Column(length = 255)
    public String question;

    /** yesno：回答是／否；value：一個值（金額、期限）；text：一段簡短描述；list：名單 */
    @Column(length = 16)
    public String kind;

    /** 數字欄位會額外用規則交叉比對 */
    public boolean numeric;

    @Column(name = "sort_order")
    public int sortOrder;

    public boolean enabled = true;
}
