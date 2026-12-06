package tw.consent.service;

import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import tw.consent.analysis.FieldSpec;
import tw.consent.model.CheckField;
import tw.consent.model.CorporateGroup;
import tw.consent.model.DocType;
import tw.consent.repo.CheckFieldRepo;
import tw.consent.repo.CorporateGroupRepo;
import tw.consent.repo.DocTypeRepo;

/**
 * 參考資料的初始內容：文件類型、檢查欄位、企業集團。啟動時自動寫入資料庫（已存在的不覆蓋）。
 *
 * <p>新增一種文件類型，只要在這裡加上類型與欄位（並視需要在 RuleAnalyzer 補上規則），不需要改動分析流程。
 */
@Component
public class ReferenceData implements ApplicationRunner {

    public record DocTypeDef(String key, String name, List<String> keywords, List<FieldSpec> fields) {}

    public record GroupDef(String name, List<String> members, String sourceUrl, String note) {}

    public static final List<DocTypeDef> DOC_TYPES = List.of(
            new DocTypeDef("transaction", "交易／退款條款",
                    List.of("退票", "退款", "退貨", "取消", "購票", "訂票", "交易", "手續費", "改票"),
                    List.of(
                            new FieldSpec("can_cancel", "可否取消或退款", "這份條款是否允許取消、退票或退款？", "yesno", false),
                            new FieldSpec("cancel_deadline", "取消期限", "最晚什麼時候可以取消或退款？", "value", true),
                            new FieldSpec("cancel_fee", "手續費", "取消或退款要付多少手續費？", "value", true),
                            new FieldSpec("cancel_exceptions", "例外情況", "有哪些情況可以免手續費或另有規定？", "text", false))),
            new DocTypeDef("privacy", "個資／隱私政策",
                    List.of("個人資料", "個資", "隱私", "蒐集", "處理及利用", "Cookie"),
                    List.of(
                            new FieldSpec("data_collected", "蒐集的資料", "會蒐集哪些個人資料？", "list", false),
                            new FieldSpec("shared_with", "分享對象", "會把資料提供給誰？", "list", false),
                            new FieldSpec("retention", "保留期間", "資料會保留多久？", "value", true),
                            new FieldSpec("cross_border", "跨境傳輸", "資料是否可能傳輸到境外？", "yesno", false))),
            new DocTypeDef("joint_marketing", "共同行銷／行銷同意",
                    List.of("共同行銷", "交互運用", "共享成員", "行銷", "推廣"),
                    List.of(
                            new FieldSpec("partners", "分享對象企業", "資料會分享給哪些公司？", "list", false),
                            new FieldSpec("can_refuse", "可否拒絕",
                                    "可以不同意，而且不影響主要服務嗎？（可以不同意且不影響回答 yes；不同意會失去服務或優惠回答 no）",
                                    "yesno", false),
                            new FieldSpec("withdraw_method", "撤回方式", "之後想撤回，要怎麼做？", "text", false),
                            new FieldSpec("benefits", "同意的好處", "條款提到同意後可以得到什麼？", "text", false))),
            new DocTypeDef("membership", "會員／服務條款",
                    List.of("會員", "服務條款", "使用條款", "帳號", "訂閱"),
                    List.of(
                            new FieldSpec("auto_renew", "自動續約", "會不會自動續約或自動扣款？", "yesno", false),
                            new FieldSpec("termination", "帳號終止", "業者在什麼情況下可以停權或終止帳號？", "text", false),
                            new FieldSpec("dispute", "爭議處理", "發生爭議時怎麼處理、由哪個法院管轄？", "text", false))));

    public static final List<GroupDef> CORPORATE_GROUPS = List.of(
            new GroupDef("台新新光金融控股", List.of(
                    "台新新光金融控股股份有限公司",
                    "台新國際商業銀行股份有限公司",
                    "台新綜合證券股份有限公司",
                    "台新人壽保險股份有限公司",
                    "台新證券投資顧問股份有限公司",
                    "台新證券投資信託股份有限公司",
                    "台新期貨股份有限公司",
                    "新光人壽保險股份有限公司",
                    "臺灣新光商業銀行股份有限公司",
                    "元富證券股份有限公司",
                    "新光證券投資信託股份有限公司",
                    "元富期貨股份有限公司",
                    "元富證券投資顧問股份有限公司"),
                    "https://www.taishinbank.com.tw/eServiceA/newMem/step1.jsp",
                    "依台新銀行網站列出的資料共享成員整理，實際以官網為準"),
            new GroupDef("示範金融控股", List.of(
                    "示範金融控股股份有限公司",
                    "示範商業銀行股份有限公司",
                    "示範人壽保險股份有限公司",
                    "示範綜合證券股份有限公司",
                    "示範產物保險股份有限公司",
                    "示範證券投資信託股份有限公司"),
                    null,
                    "示範網站使用的虛構集團，與真實業者無關"));

    private final DocTypeRepo docTypes;
    private final CheckFieldRepo checkFields;
    private final CorporateGroupRepo groups;

    public ReferenceData(DocTypeRepo docTypes, CheckFieldRepo checkFields, CorporateGroupRepo groups) {
        this.docTypes = docTypes;
        this.checkFields = checkFields;
        this.groups = groups;
    }

    @Override
    public void run(ApplicationArguments args) {
        seed();
    }

    @Transactional
    public void seed() {
        for (DocTypeDef t : DOC_TYPES) {
            if (!docTypes.existsById(t.key())) {
                DocType d = new DocType();
                d.key = t.key();
                d.name = t.name();
                d.keywords = new ArrayList<>(t.keywords());
                docTypes.save(d);
            }
            for (int order = 0; order < t.fields().size(); order++) {
                FieldSpec f = t.fields().get(order);
                if (!checkFields.existsById(f.key())) {
                    CheckField c = new CheckField();
                    c.key = f.key();
                    c.docTypeKey = t.key();
                    c.label = f.label();
                    c.question = f.question();
                    c.kind = f.kind();
                    c.numeric = f.numeric();
                    c.sortOrder = order;
                    checkFields.save(c);
                }
            }
        }
        for (GroupDef g : CORPORATE_GROUPS) {
            if (groups.findByName(g.name()).isEmpty()) {
                CorporateGroup c = new CorporateGroup();
                c.name = g.name();
                c.members = new ArrayList<>(g.members());
                c.sourceUrl = g.sourceUrl();
                c.note = g.note();
                groups.save(c);
            }
        }
    }
}
