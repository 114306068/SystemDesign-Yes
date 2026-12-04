"""參考資料的初始內容：文件類型、檢查欄位、企業集團。

新增一種文件類型，只要在這裡加上類型與欄位（並視需要補上規則），
不需要改動分析流程。
"""
from sqlalchemy.orm import Session

from .models import CheckField, CorporateGroup, DocType

DOC_TYPES = [
    {
        "key": "transaction",
        "name": "交易／退款條款",
        "keywords": ["退票", "退款", "退貨", "取消", "購票", "訂票", "交易", "手續費", "改票"],
        "fields": [
            ("can_cancel", "可否取消或退款", "這份條款是否允許取消、退票或退款？", "yesno", False),
            ("cancel_deadline", "取消期限", "最晚什麼時候可以取消或退款？", "value", True),
            ("cancel_fee", "手續費", "取消或退款要付多少手續費？", "value", True),
            ("cancel_exceptions", "例外情況", "有哪些情況可以免手續費或另有規定？", "text", False),
        ],
    },
    {
        "key": "privacy",
        "name": "個資／隱私政策",
        "keywords": ["個人資料", "個資", "隱私", "蒐集", "處理及利用", "Cookie"],
        "fields": [
            ("data_collected", "蒐集的資料", "會蒐集哪些個人資料？", "list", False),
            ("shared_with", "分享對象", "會把資料提供給誰？", "list", False),
            ("retention", "保留期間", "資料會保留多久？", "value", True),
            ("cross_border", "跨境傳輸", "資料是否可能傳輸到境外？", "yesno", False),
        ],
    },
    {
        "key": "joint_marketing",
        "name": "共同行銷／行銷同意",
        "keywords": ["共同行銷", "交互運用", "共享成員", "行銷", "推廣"],
        "fields": [
            ("partners", "分享對象企業", "資料會分享給哪些公司？", "list", False),
            ("can_refuse", "可否拒絕", "可以不同意，而且不影響主要服務嗎？（可以不同意且不影響回答 yes；不同意會失去服務或優惠回答 no）", "yesno", False),
            ("withdraw_method", "撤回方式", "之後想撤回，要怎麼做？", "text", False),
            ("benefits", "同意的好處", "條款提到同意後可以得到什麼？", "text", False),
        ],
    },
    {
        "key": "membership",
        "name": "會員／服務條款",
        "keywords": ["會員", "服務條款", "使用條款", "帳號", "訂閱"],
        "fields": [
            ("auto_renew", "自動續約", "會不會自動續約或自動扣款？", "yesno", False),
            ("termination", "帳號終止", "業者在什麼情況下可以停權或終止帳號？", "text", False),
            ("dispute", "爭議處理", "發生爭議時怎麼處理、由哪個法院管轄？", "text", False),
        ],
    },
]

CORPORATE_GROUPS = [
    {
        "name": "台新新光金融控股",
        "members": [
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
            "元富證券投資顧問股份有限公司",
        ],
        "source_url": "https://www.taishinbank.com.tw/eServiceA/newMem/step1.jsp",
        "note": "依台新銀行網站列出的資料共享成員整理，實際以官網為準",
    },
    {
        "name": "示範金融控股",
        "members": [
            "示範金融控股股份有限公司",
            "示範商業銀行股份有限公司",
            "示範人壽保險股份有限公司",
            "示範綜合證券股份有限公司",
            "示範產物保險股份有限公司",
            "示範證券投資信託股份有限公司",
        ],
        "source_url": None,
        "note": "示範網站使用的虛構集團，與真實業者無關",
    },
]


def seed_reference_data(db: Session) -> None:
    for t in DOC_TYPES:
        doc_type = db.get(DocType, t["key"])
        if doc_type is None:
            doc_type = DocType(key=t["key"], name=t["name"], keywords=t["keywords"])
            db.add(doc_type)
        for order, (key, label, question, kind, numeric) in enumerate(t["fields"]):
            if db.get(CheckField, key) is None:
                db.add(
                    CheckField(
                        key=key,
                        doc_type_key=t["key"],
                        label=label,
                        question=question,
                        kind=kind,
                        numeric=numeric,
                        sort_order=order,
                    )
                )
    for g in CORPORATE_GROUPS:
        if db.query(CorporateGroup).filter_by(name=g["name"]).first() is None:
            db.add(CorporateGroup(**g))
    db.commit()
