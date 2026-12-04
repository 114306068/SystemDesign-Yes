"""分析條款的主流程（對應 DFD 2.0 第 1 層）。

2.1 正規化與雜湊 → 2.2 文件分類 → 2.3 查詢快取 → 2.4 分析（AI 或規則）與驗證 → 2.5 儲存結果

快取命中時不會呼叫 AI。條款改版時，舊版本標為過期；
已經人工確認的欄位，如果引文在新版仍一字不差地存在，就沿用確認結果。
"""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from zoneinfo import ZoneInfo
from urllib.parse import urlsplit

from sqlalchemy.orm import Session

from .analyzers.base import FieldAnswer, FieldSpec
from .analyzers.rules import RuleAnalyzer
from .classifier import classify
from .config import Settings
from .models import (
    AnalysisResult,
    CheckField,
    CorporateGroup,
    DocType,
    SourceVersionHistory,
    TermsSource,
    TermsVersion,
    Website,
)
from .text_utils import content_hash, locate, normalize, paragraph_hashes
from .verifier import consensus, verify

CONFIDENCE_LABELS = {
    "confirmed": "人工已確認",
    "community": "使用者已確認",
    "ai": "AI 初判",
    "rules": "規則判斷",
}


def now() -> datetime:
    return datetime.now(timezone.utc)


def local_date(dt: datetime, tz: str) -> str:
    if dt.tzinfo is None:  # SQLite 讀回來的時間沒有時區，存的是 UTC
        dt = dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(ZoneInfo(tz)).date().isoformat()


def domain_of(url: str) -> str:
    return (urlsplit(url).hostname or "").lower()


def get_or_create_website(db: Session, url: str) -> Website:
    domain = domain_of(url) or "unknown"
    site = db.query(Website).filter_by(domain=domain).first()
    if site is None:
        site = Website(domain=domain)
        db.add(site)
        db.flush()
    return site


def field_specs(db: Session, doc_type_key: str) -> list[FieldSpec]:
    rows = (
        db.query(CheckField)
        .filter_by(doc_type_key=doc_type_key, enabled=True)
        .order_by(CheckField.sort_order)
        .all()
    )
    return [FieldSpec(r.key, r.label, r.question, r.kind, r.numeric) for r in rows]


def run_ai_consensus(ai, text: str, doc_type_key: str, doc_type_name: str, fields: list[FieldSpec],
                     rule_answers: list[FieldAnswer], settings: Settings) -> list[FieldAnswer]:
    """請 AI 分析數次（同時發出，不必排隊等），逐一驗證後取共識。"""
    limit = settings.max_quote_chars
    n = max(1, settings.consensus_runs)

    def one_run(_):
        raw = ai.analyze(text[: settings.max_analysis_chars], doc_type_key, fields, doc_type_name=doc_type_name)
        return [verify(a, f, text, limit, rule_answer=r)[0] for a, f, r in zip(raw, fields, rule_answers)]

    if n == 1:
        runs = [one_run(0)]
    else:
        with ThreadPoolExecutor(max_workers=n) as pool:
            runs = list(pool.map(one_run, range(n)))
    verified_rules = [verify(r, f, text, limit)[0] for r, f in zip(rule_answers, fields)]
    return consensus(runs, fields, text, rule_answers=verified_rules)


class Pipeline:
    def __init__(self, settings: Settings, ai_analyzer=None):
        self.settings = settings
        self.rules = RuleAnalyzer()
        self.ai = ai_analyzer

    # ---------- 2.4 分析與驗證 ----------

    def _analyze(self, text: str, doc_type: DocType, fields: list[FieldSpec]) -> tuple[list[tuple[FieldAnswer, int | None]], str]:
        rule_answers = self.rules.analyze(text, doc_type.key, fields)
        limit = self.settings.max_quote_chars

        if self.ai is None:
            verified = [verify(a, f, text, limit) for a, f in zip(rule_answers, fields)]
            return verified, "rules"

        agreed = run_ai_consensus(self.ai, text, doc_type.key, doc_type.name, fields, rule_answers, self.settings)
        # 重新定位共識答案的引文位置
        out = []
        for a in agreed:
            span = locate(a.quote, text) if a.quote else None
            out.append((a, span[0] if span else None))
        return out, self.ai.name

    # ---------- 主流程 ----------

    def analyze_document(self, db: Session, url: str, title: str, raw_text: str) -> dict:
        text = normalize(raw_text)  # 2.1
        h = content_hash(text)
        site = get_or_create_website(db, url)

        source = db.query(TermsSource).filter_by(url=url).first()
        if source is None:
            source = TermsSource(url=url, website_id=site.id)
            db.add(source)
            db.flush()
        source.last_seen = now()

        version = db.query(TermsVersion).filter_by(content_hash=h).first()  # 2.3 查快取
        cache_hit = version is not None
        previous = source.current_version if source.current_version_id else None

        if version is None:
            doc_type_key = classify(title, text)  # 2.2
            doc_type = db.get(DocType, doc_type_key)
            fields = field_specs(db, doc_type_key)
            analyzed, analyzer_name = self._analyze(text, doc_type, fields)

            version = TermsVersion(
                content_hash=h,
                doc_type_key=doc_type_key,
                title=(title or "")[:255],
                paragraph_hashes=paragraph_hashes(text),
                char_count=len(text),
                truncated=self.ai is not None and len(text) > self.settings.max_analysis_chars,
                analyzer=analyzer_name,
            )
            db.add(version)
            db.flush()
            carried = self._carry_over_confirmed(db, previous, text) if previous else {}
            for answer, start in analyzed:
                if answer.key in carried:
                    old = carried[answer.key]
                    db.add(AnalysisResult(
                        version_id=version.id, field_key=answer.key, status=old.status,
                        value=old.value, quote=old.quote, quote_start=locate(old.quote, text)[0],
                        confidence="confirmed", note="沿用上一版的人工確認（引文未變動）",
                    ))
                    continue
                db.add(AnalysisResult(
                    version_id=version.id,
                    field_key=answer.key,
                    status=answer.status,
                    value=answer.value,
                    quote=answer.quote,
                    quote_start=start,
                    confidence="rules" if analyzer_name == "rules" else "ai",
                    note=answer.note,
                ))
            db.flush()

        version.hits += 1

        # 2.5 更新網址與版本的關係：同一網址出現新雜湊值 = 條款改版
        if source.current_version_id != version.id:
            if source.current_version_id is not None:
                db.query(SourceVersionHistory).filter_by(
                    source_id=source.id, version_id=source.current_version_id, superseded_at=None
                ).update({"superseded_at": now()})
            db.add(SourceVersionHistory(source_id=source.id, version_id=version.id))
            source.current_version_id = version.id
        db.commit()
        db.refresh(version)

        card = self.document_card(db, version, url)
        card["cache_hit"] = cache_hit
        if previous is not None and previous.id != version.id:
            card["changed_from_previous"] = diff_versions(previous, version, self.settings.timezone)
        return card

    def _carry_over_confirmed(self, db: Session, previous: TermsVersion, text: str) -> dict:
        carried = {}
        for r in previous.results:
            if r.confidence == "confirmed" and r.quote and locate(r.quote, text):
                carried[r.field_key] = r
        return carried

    # ---------- 卡片輸出 ----------

    def document_card(self, db: Session, version: TermsVersion, url: str) -> dict:
        doc_type = db.get(DocType, version.doc_type_key)
        results = sorted(version.results, key=lambda r: r.field.sort_order)
        groups = db.query(CorporateGroup).all()
        fields = []
        for r in results:
            item = result_to_dict(r)
            if r.field_key == "partners" and r.value:
                item["groups"] = match_groups(r.value, groups)
                item["count"] = len([v for v in r.value.split("、") if v])
            fields.append(item)
        return {
            "url": url,
            "title": version.title,
            "content_hash": version.content_hash,
            "doc_type": doc_type.key,
            "doc_type_name": doc_type.name,
            "analyzed_at": local_date(version.created_at, self.settings.timezone),
            "analyzer": version.analyzer,
            "truncated": version.truncated,
            "fields": fields,
        }


def result_to_dict(r: AnalysisResult) -> dict:
    return {
        "result_id": r.id,
        "key": r.field_key,
        "label": r.field.label,
        "kind": r.field.kind,
        "status": r.status,
        "value": r.value,
        "quote": r.quote,
        "quote_start": r.quote_start,
        "confidence": r.confidence if r.status not in ("undetermined",) else "undetermined",
        "confidence_label": CONFIDENCE_LABELS.get(r.confidence, "") if r.status != "undetermined" else "無法判斷",
        "confirm_votes": r.confirm_votes,
    }


def match_groups(value: str, groups: list[CorporateGroup]) -> list[dict]:
    matched = []
    for g in groups:
        hits = [m for m in g.members if m in value]
        if hits:
            matched.append({"name": g.name, "matched": len(hits), "total_members": len(g.members)})
    return matched


def diff_versions(old: TermsVersion, new: TermsVersion, tz: str = "Asia/Taipei") -> dict:
    old_by_key = {r.field_key: r for r in old.results}
    changed_fields = []
    for r in new.results:
        o = old_by_key.get(r.field_key)
        if o is None or o.status != r.status or (o.value or "") != (r.value or ""):
            changed_fields.append({
                "key": r.field_key,
                "label": r.field.label,
                "before": o.value or STATUS_TEXT.get(o.status, o.status) if o else None,
                "after": r.value or STATUS_TEXT.get(r.status, r.status),
            })
    old_p, new_p = set(old.paragraph_hashes), set(new.paragraph_hashes)
    return {
        "previous_hash": old.content_hash,
        "previous_analyzed_at": local_date(old.created_at, tz),
        "changed_paragraphs": len(new_p - old_p),
        "removed_paragraphs": len(old_p - new_p),
        "changed_fields": changed_fields,
    }


STATUS_TEXT = {
    "yes": "是",
    "no": "否",
    "not_mentioned": "條款未提及",
    "undetermined": "無法判斷",
}
