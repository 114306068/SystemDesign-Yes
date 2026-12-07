package tw.consent.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tw.consent.model.CheckField;
import tw.consent.model.CorporateGroup;
import tw.consent.model.DocType;
import tw.consent.model.Website;
import tw.consent.repo.CheckFieldRepo;
import tw.consent.repo.CorporateGroupRepo;
import tw.consent.repo.DocTypeRepo;
import tw.consent.repo.WebsiteRepo;

/**
 * 管理員維護參考資料（D2）：文件類型與檢查欄位、企業集團、網站是否支援自動分析。
 * 系統第一次啟動時的初始資料由 {@link ReferenceData} 建立。
 */
@Service
public class ReferenceService {

    private final DocTypeRepo docTypes;
    private final CheckFieldRepo checkFields;
    private final CorporateGroupRepo groups;
    private final WebsiteRepo websites;

    public ReferenceService(DocTypeRepo docTypes, CheckFieldRepo checkFields, CorporateGroupRepo groups,
                            WebsiteRepo websites) {
        this.docTypes = docTypes;
        this.checkFields = checkFields;
        this.groups = groups;
        this.websites = websites;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> all() {
        List<Map<String, Object>> types = new ArrayList<>();
        for (DocType t : docTypes.findAll()) {
            List<Map<String, Object>> fields = new ArrayList<>();
            for (CheckField f : checkFields.findByDocTypeKeyOrderBySortOrder(t.key)) {
                Map<String, Object> fm = new LinkedHashMap<>();
                fm.put("key", f.key);
                fm.put("label", f.label);
                fm.put("question", f.question);
                fm.put("kind", f.kind);
                fm.put("numeric", f.numeric);
                fm.put("enabled", f.enabled);
                fields.add(fm);
            }
            Map<String, Object> tm = new LinkedHashMap<>();
            tm.put("key", t.key);
            tm.put("name", t.name);
            tm.put("fields", fields);
            types.add(tm);
        }
        List<Map<String, Object>> groupList = new ArrayList<>();
        for (CorporateGroup g : groups.findAll()) {
            Map<String, Object> gm = new LinkedHashMap<>();
            gm.put("id", g.id);
            gm.put("name", g.name);
            gm.put("members", g.members);
            gm.put("source_url", g.sourceUrl);
            gm.put("note", g.note);
            groupList.add(gm);
        }
        List<Map<String, Object>> siteList = new ArrayList<>();
        for (Website w : websites.findAll()) {
            Map<String, Object> wm = new LinkedHashMap<>();
            wm.put("domain", w.domain);
            wm.put("allowed", w.allowed);
            siteList.add(wm);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("doc_types", types);
        m.put("groups", groupList);
        m.put("websites", siteList);
        return m;
    }

    /** 準確率不夠的欄位可以先關閉，新分析就不會產生這個欄位。 */
    @Transactional
    public boolean setFieldEnabled(String key, boolean enabled) {
        CheckField field = checkFields.findById(key).orElseThrow(() -> ServiceException.notFound("找不到這個欄位"));
        field.enabled = enabled;
        checkFields.save(field);
        return field.enabled;
    }

    /** 新增或更新企業集團（以名稱辨識） */
    @Transactional
    public CorporateGroup saveGroup(String name, List<String> members, String sourceUrl, String note) {
        CorporateGroup group = groups.findByName(name).orElseGet(() -> {
            CorporateGroup g = new CorporateGroup();
            g.name = name;
            return g;
        });
        group.members = members.stream().map(String::strip).filter(m -> !m.isEmpty())
                .collect(Collectors.toCollection(ArrayList::new));
        group.sourceUrl = sourceUrl;
        group.note = note;
        return groups.save(group);
    }

    /** 網站明確禁止自動化存取時，設為不支援。 */
    @Transactional
    public boolean setWebsiteAllowed(String domain, boolean allowed) {
        Website site = websites.findByDomain(domain).orElseGet(() -> {
            Website w = new Website();
            w.domain = domain;
            return w;
        });
        site.allowed = allowed;
        websites.save(site);
        return site.allowed;
    }
}
