"""「同意前十秒」後端服務。

啟動：uvicorn app.main:app --reload（在 backend 資料夾下執行）
- /api/...        給瀏覽器擴充功能使用的 API
- /admin          管理後台（審核回報、校正結果、維護參考資料）
- /try            網頁版：貼上條款文字直接產生卡片
- /demo/          示範網站（虛構的訂票、信用卡、購物頁面）
"""
import logging
from datetime import datetime, timezone
from pathlib import Path

import httpx
from fastapi import Depends, FastAPI, Header, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, HTMLResponse, PlainTextResponse, Response
from fastapi.staticfiles import StaticFiles
from sqlalchemy import func
from sqlalchemy.orm import Session

from .analyzers.rules import detect_requirement, infer_requirement_from_documents
from .config import Settings, settings as default_settings
from .db import Base, make_session_factory
from .models import (
    AnalysisResult,
    CheckField,
    ConsentItem,
    ConsentItemDocument,
    ConsentRecordSync,
    CorporateGroup,
    CorrectionLog,
    DocType,
    ErrorReport,
    ResultVote,
    SourceVersionHistory,
    TermsSource,
    TermsVersion,
    Website,
)
from .pipeline import Pipeline, diff_versions, domain_of, get_or_create_website, result_to_dict
from .schemas import (
    AnalyzeIn,
    ConsentRecordsIn,
    CorrectIn,
    FieldToggleIn,
    GroupIn,
    ReportIn,
    TryIn,
    VersionCheckIn,
    VoteIn,
    WebsiteIn,
)
from .seed import seed_reference_data
from .text_utils import html_to_text, locate, normalize, sha256

logger = logging.getLogger("consent")


def _analysis_error_message(err: Exception) -> str:
    """把 AI 服務的錯誤翻成使用者看得懂的說明（後端視窗會印出完整錯誤）。"""
    try:
        import anthropic
    except ImportError:  # 沒裝 SDK 時不會走到 AI 分析
        anthropic = None
    if anthropic is not None:
        if isinstance(err, anthropic.AuthenticationError):
            return "AI 分析失敗：API 金鑰無效，請檢查 ANTHROPIC_API_KEY"
        if isinstance(err, anthropic.PermissionDeniedError):
            return "AI 分析失敗：這組 API 金鑰沒有使用權限"
        if isinstance(err, anthropic.NotFoundError):
            return "AI 分析失敗：找不到指定的模型，請檢查 ANTHROPIC_MODEL"
        if isinstance(err, anthropic.RateLimitError):
            return "AI 分析失敗：請求太頻繁，請稍後再試"
        if isinstance(err, anthropic.APIConnectionError):
            return "AI 分析失敗：連不上 AI 服務，請檢查網路"
        if isinstance(err, anthropic.BadRequestError):
            if "credit" in str(err).lower():
                return "AI 分析失敗：API 帳戶額度不足，請到 Anthropic Console 儲值"
            return f"AI 分析失敗：請求格式錯誤（{str(err)[:120]}）"
        if isinstance(err, anthropic.APIStatusError):
            return f"AI 分析失敗：AI 服務暫時無法使用（{err.status_code}），請稍後再試"
    return f"AI 分析失敗：{str(err)[:120] or type(err).__name__}"

APP_DIR = Path(__file__).parent
EXTENSION_DIR = APP_DIR.parent.parent / "extension"


def _default_ai(settings: Settings):
    if not settings.anthropic_api_key:
        return None
    from .analyzers.llm import ClaudeAnalyzer

    return ClaudeAnalyzer(settings.anthropic_api_key, settings.anthropic_model, settings.anthropic_effort)


def create_app(settings: Settings = default_settings, ai_analyzer="auto") -> FastAPI:
    engine, SessionLocal = make_session_factory(settings.database_url)
    Base.metadata.create_all(engine)
    with SessionLocal() as db:
        seed_reference_data(db)

    pipeline = Pipeline(settings, _default_ai(settings) if ai_analyzer == "auto" else ai_analyzer)
    demo_state = {"rail_version": 1}

    app = FastAPI(title="同意前十秒 API", version="0.1.0")
    app.state.pipeline = pipeline
    app.state.session_factory = SessionLocal
    # 擴充功能從各網站的頁面呼叫 API，因此允許跨來源請求；API 不使用 Cookie
    app.add_middleware(CORSMiddleware, allow_origins=["*"], allow_methods=["*"], allow_headers=["*"])

    def get_db():
        db = SessionLocal()
        try:
            yield db
        finally:
            db.close()

    def require_admin(x_admin_token: str = Header(default="")):
        if x_admin_token != settings.admin_token:
            raise HTTPException(401, "管理員權杖錯誤")

    # ================= 公開 API =================

    @app.get("/api/health")
    def health():
        return {
            "ok": True,
            "analyzer": pipeline.ai.name if pipeline.ai else "rules",
            "consensus_runs": settings.consensus_runs if pipeline.ai else 1,
        }

    @app.post("/api/analyze")
    def analyze(body: AnalyzeIn, db: Session = Depends(get_db)):
        """DFD 1.0 → 2.0 → 3.0：分析一個勾選框背後的所有條款，回傳十秒卡片。"""
        site = get_or_create_website(db, body.page_url)
        if not site.allowed:
            raise HTTPException(403, "此網站已設定為不支援自動分析，請直接閱讀原文")

        requirement, reason, inferred = detect_requirement(body.consent_text, body.dom_required, body.dom_signals)
        documents = []
        for doc in body.documents:
            if domain_of(doc.url) and not _site_allowed(db, doc.url):
                documents.append({"url": doc.url, "title": doc.title, "error": "此網站不支援自動分析"})
                continue
            if len(normalize(doc.text)) < 20:
                documents.append({"url": doc.url, "title": doc.title, "error": "讀不到條款內容，請直接閱讀原文"})
                continue
            try:
                documents.append(pipeline.analyze_document(db, doc.url, doc.title, doc.text))
            except Exception as err:  # AI 服務出錯（金鑰、額度、網路等）時，不要讓整張卡片失敗
                logger.exception("分析失敗：%s", doc.url)
                documents.append({"url": doc.url, "title": doc.title, "error": _analysis_error_message(err)})

        # 勾選文字和網頁都沒說明時，從條款內容判斷或推測
        if requirement == "unknown":
            guess = infer_requirement_from_documents(documents)
            if guess:
                requirement, reason, inferred = guess

        item = _upsert_consent_item(db, site, body.consent_text, requirement, documents)
        return {
            "consent_item_id": item.id if item else None,
            "requirement": requirement,
            "requirement_reason": reason,
            "requirement_inferred": inferred,
            "documents": documents,
            "overview": _overview(documents),
            "disclaimer": "本卡片只摘錄條款內容，不構成法律意見，一切以條款原文為準。",
        }

    @app.post("/api/try")
    def try_text(body: TryIn, db: Session = Depends(get_db)):
        """網頁版：使用者自己貼上條款文字。"""
        url = f"manual://{sha256(normalize(body.text))[:16]}"
        card = pipeline.analyze_document(db, url, body.title, body.text)
        requirement, reason, inferred = detect_requirement(body.consent_text, None)
        if requirement == "unknown":
            guess = infer_requirement_from_documents([card])
            if guess:
                requirement, reason, inferred = guess
        return {"requirement": requirement, "requirement_reason": reason, "requirement_inferred": inferred,
                "documents": [card],
                "overview": _overview([card]),
                "disclaimer": "本卡片只摘錄條款內容，不構成法律意見，一切以條款原文為準。"}

    @app.get("/api/cards/{content_hash}")
    def card_by_hash(content_hash: str, db: Session = Depends(get_db)):
        version = db.query(TermsVersion).filter_by(content_hash=content_hash).first()
        if version is None:
            raise HTTPException(404, "尚未分析過這份條款")
        return pipeline.document_card(db, version, url="")

    @app.post("/api/results/{result_id}/confirm")
    def confirm_result(result_id: int, body: VoteIn, db: Session = Depends(get_db)):
        """使用者點「原文確實這樣寫」。"""
        result = db.get(AnalysisResult, result_id)
        if result is None:
            raise HTTPException(404, "找不到這筆結果")
        exists = db.query(ResultVote).filter_by(result_id=result_id, device_id=body.device_id).first()
        if exists is None:
            db.add(ResultVote(result_id=result_id, device_id=body.device_id))
            result.confirm_votes += 1
            pending = db.query(ErrorReport).filter_by(result_id=result_id, status="pending").count()
            if (
                result.confidence in ("ai", "rules")
                and result.status != "undetermined"
                and result.confirm_votes >= settings.community_confirm_threshold
                and pending == 0
            ):
                result.confidence = "community"
            db.commit()
        return result_to_dict(result)

    @app.post("/api/results/{result_id}/report")
    def report_result(result_id: int, body: ReportIn, db: Session = Depends(get_db)):
        """使用者回報分析錯誤，排入管理員審核。"""
        result = db.get(AnalysisResult, result_id)
        if result is None:
            raise HTTPException(404, "找不到這筆結果")
        db.add(ErrorReport(result_id=result_id, device_id=body.device_id, message=body.message))
        # 有人回報的結果，不再顯示為「使用者已確認」
        if result.confidence == "community":
            result.confidence = "ai"
        db.commit()
        return {"ok": True, "message": "已收到回報，管理員會確認原文後修正。"}

    @app.post("/api/versions/check")
    def check_versions(body: VersionCheckIn, db: Session = Depends(get_db)):
        """擴充功能每天呼叫一次：使用者同意過的條款是否已改版。"""
        out = []
        for item in body.items:
            source = db.query(TermsSource).filter_by(url=item.url).first()
            if source is None or source.current_version is None:
                out.append({"url": item.url, "content_hash": item.content_hash, "known": False})
                continue
            current = source.current_version
            entry = {"url": item.url, "content_hash": item.content_hash, "known": True,
                     "current": current.content_hash == item.content_hash,
                     "current_hash": current.content_hash}
            if not entry["current"]:
                old = db.query(TermsVersion).filter_by(content_hash=item.content_hash).first()
                if old is not None:
                    entry["changes"] = diff_versions(old, current, settings.timezone)
                entry["card"] = pipeline.document_card(db, current, item.url)
            out.append(entry)
        return {"items": out}

    @app.get("/api/consents")
    def get_consents(x_device_id: str = Header(min_length=8), db: Session = Depends(get_db)):
        rows = db.query(ConsentRecordSync).filter_by(device_id=x_device_id).all()
        return {"records": [r.data for r in rows]}

    @app.put("/api/consents")
    def put_consents(body: ConsentRecordsIn, x_device_id: str = Header(min_length=8),
                     db: Session = Depends(get_db)):
        """使用者開啟同步時，上傳本機的同意紀錄（整批覆蓋）。"""
        db.query(ConsentRecordSync).filter_by(device_id=x_device_id).delete()
        for rec in body.records:
            rid = str(rec.get("id", ""))[:64]
            if rid:
                db.add(ConsentRecordSync(device_id=x_device_id, record_id=rid, data=rec))
        db.commit()
        return {"ok": True, "count": len(body.records)}

    @app.delete("/api/consents")
    def delete_consents(x_device_id: str = Header(min_length=8), db: Session = Depends(get_db)):
        db.query(ConsentRecordSync).filter_by(device_id=x_device_id).delete()
        db.commit()
        return {"ok": True}

    # ================= 管理後台 API =================

    admin = [Depends(require_admin)]

    @app.get("/admin/api/stats", dependencies=admin)
    def admin_stats(db: Session = Depends(get_db)):
        by_conf = dict(
            db.query(AnalysisResult.confidence, func.count()).group_by(AnalysisResult.confidence).all()
        )
        return {
            "versions": db.query(TermsVersion).count(),
            "sources": db.query(TermsSource).count(),
            "results": db.query(AnalysisResult).count(),
            "undetermined": db.query(AnalysisResult).filter_by(status="undetermined").count(),
            "pending_reports": db.query(ErrorReport).filter_by(status="pending").count(),
            "by_confidence": by_conf,
            "analyzer": pipeline.ai.name if pipeline.ai else "rules",
        }

    @app.get("/admin/api/queue", dependencies=admin)
    def admin_queue(db: Session = Depends(get_db)):
        """待審核清單：有人回報的、或系統判斷不確定的欄位，依熱門程度排序。"""
        pending_ids = {r.result_id for r in db.query(ErrorReport).filter_by(status="pending")}
        rows = (
            db.query(AnalysisResult)
            .join(TermsVersion)
            .filter((AnalysisResult.status == "undetermined") | (AnalysisResult.id.in_(pending_ids)))
            .filter(AnalysisResult.confidence != "confirmed")
            .order_by(TermsVersion.hits.desc())
            .all()
        )
        out = []
        for r in rows:
            reports = db.query(ErrorReport).filter_by(result_id=r.id, status="pending").all()
            out.append({
                **result_to_dict(r),
                "note": r.note,
                "doc_title": r.version.title,
                "version_hits": r.version.hits,
                "sources": _sources_of(db, r.version),
                "reports": [{"id": e.id, "message": e.message, "created_at": e.created_at.isoformat()}
                            for e in reports],
            })
        out.sort(key=lambda x: (-len(x["reports"]), -x["version_hits"]))
        return {"items": out}

    @app.get("/admin/api/versions", dependencies=admin)
    def admin_versions(db: Session = Depends(get_db)):
        versions = db.query(TermsVersion).order_by(TermsVersion.hits.desc()).limit(200).all()
        return {"items": [{
            "id": v.id, "title": v.title, "doc_type": v.doc_type_key, "hits": v.hits,
            "analyzer": v.analyzer, "created_at": v.created_at.isoformat(),
            "content_hash": v.content_hash, "sources": _sources_of(db, v),
            "fields": [{**result_to_dict(r), "note": r.note} for r in v.results],
        } for v in versions]}

    @app.get("/admin/api/sources/text", dependencies=admin)
    def admin_source_text(url: str):
        """即時讀取原網址的條款文字供管理員核對。只讀一頁、不儲存。"""
        if not url.startswith(("http://", "https://")):
            raise HTTPException(400, "只能讀取 http(s) 網址")
        try:
            resp = httpx.get(url, timeout=10, follow_redirects=True,
                             headers={"User-Agent": "ConsentTenSeconds-Admin/0.1"})
            resp.raise_for_status()
        except httpx.HTTPError as exc:
            raise HTTPException(502, f"無法讀取原網址：{exc}") from exc
        title, text = html_to_text(resp.text)
        text = normalize(text)
        return {"url": url, "title": title, "text": text, "content_hash": sha256(text)}

    @app.post("/admin/api/results/{result_id}/correct", dependencies=admin)
    def admin_correct(result_id: int, body: CorrectIn, db: Session = Depends(get_db)):
        result = db.get(AnalysisResult, result_id)
        if result is None:
            raise HTTPException(404, "找不到這筆結果")
        quote_start = None
        if body.status in ("yes", "no", "value"):
            if not body.quote:
                raise HTTPException(400, "是／否／數值的判斷必須附上原文引文")
            if body.source_text:
                span = locate(body.quote, normalize(body.source_text))
                if span is None:
                    raise HTTPException(400, "引文不在原網址的條款文字中，請確認後再送出")
                quote_start = span[0]
        before = _snapshot(result)
        result.status = body.status
        result.value = body.value if body.status == "value" else None
        result.quote = body.quote[: settings.max_quote_chars] if body.quote else None
        result.quote_start = quote_start
        result.confidence = "confirmed"
        result.note = None
        result.updated_at = datetime.now(timezone.utc)
        db.add(CorrectionLog(result_id=result.id, before=before, after=_snapshot(result),
                             reason=body.reason or "人工校正"))
        _resolve_reports(db, result.id, "corrected")
        db.commit()
        return result_to_dict(result)

    @app.post("/admin/api/results/{result_id}/approve", dependencies=admin)
    def admin_approve(result_id: int, db: Session = Depends(get_db)):
        """原判斷正確：標為人工已確認，並把待處理的回報結案為不成立。"""
        result = db.get(AnalysisResult, result_id)
        if result is None:
            raise HTTPException(404, "找不到這筆結果")
        if result.status == "undetermined":
            raise HTTPException(400, "「無法判斷」的欄位請用校正功能填入正確答案")
        before = _snapshot(result)
        result.confidence = "confirmed"
        db.add(CorrectionLog(result_id=result.id, before=before, after=_snapshot(result), reason="確認原判斷正確"))
        _resolve_reports(db, result.id, "rejected")
        db.commit()
        return result_to_dict(result)

    @app.get("/admin/api/results/{result_id}/logs", dependencies=admin)
    def admin_logs(result_id: int, db: Session = Depends(get_db)):
        logs = db.query(CorrectionLog).filter_by(result_id=result_id).order_by(CorrectionLog.id).all()
        return {"items": [{"before": l.before, "after": l.after, "reason": l.reason,
                           "created_at": l.created_at.isoformat()} for l in logs]}

    @app.get("/admin/api/reference", dependencies=admin)
    def admin_reference(db: Session = Depends(get_db)):
        return {
            "doc_types": [{
                "key": t.key, "name": t.name,
                "fields": [{"key": f.key, "label": f.label, "question": f.question, "kind": f.kind,
                            "numeric": f.numeric, "enabled": f.enabled} for f in t.fields],
            } for t in db.query(DocType).all()],
            "groups": [{"id": g.id, "name": g.name, "members": g.members, "source_url": g.source_url,
                        "note": g.note} for g in db.query(CorporateGroup).all()],
            "websites": [{"domain": w.domain, "allowed": w.allowed} for w in db.query(Website).all()],
        }

    @app.put("/admin/api/fields/{key}", dependencies=admin)
    def admin_toggle_field(key: str, body: FieldToggleIn, db: Session = Depends(get_db)):
        """準確率不夠的欄位可以先關閉，新分析就不會產生這個欄位。"""
        field = db.get(CheckField, key)
        if field is None:
            raise HTTPException(404, "找不到這個欄位")
        field.enabled = body.enabled
        db.commit()
        return {"key": key, "enabled": field.enabled}

    @app.post("/admin/api/groups", dependencies=admin)
    def admin_upsert_group(body: GroupIn, db: Session = Depends(get_db)):
        group = db.query(CorporateGroup).filter_by(name=body.name).first()
        if group is None:
            group = CorporateGroup(name=body.name)
            db.add(group)
        group.members = [m.strip() for m in body.members if m.strip()]
        group.source_url = body.source_url
        group.note = body.note
        db.commit()
        return {"id": group.id, "name": group.name, "members": group.members}

    @app.put("/admin/api/websites/{domain}", dependencies=admin)
    def admin_website(domain: str, body: WebsiteIn, db: Session = Depends(get_db)):
        """網站明確禁止自動化存取時，設為不支援。"""
        site = db.query(Website).filter_by(domain=domain).first()
        if site is None:
            site = Website(domain=domain)
            db.add(site)
        site.allowed = body.allowed
        db.commit()
        return {"domain": domain, "allowed": site.allowed}

    # ================= 頁面 =================

    @app.get("/", response_class=HTMLResponse)
    def home():
        return (APP_DIR / "static" / "index.html").read_text(encoding="utf-8")

    @app.get("/admin", response_class=HTMLResponse)
    def admin_page():
        return (APP_DIR / "static" / "admin.html").read_text(encoding="utf-8")

    @app.get("/try", response_class=HTMLResponse)
    def try_page():
        return (APP_DIR / "static" / "try.html").read_text(encoding="utf-8")

    @app.get("/favicon.ico", include_in_schema=False)
    def favicon():
        return Response(status_code=204)

    @app.get("/robots.txt", response_class=PlainTextResponse)
    def robots():
        return "User-agent: *\nAllow: /demo/\nDisallow: /admin\n"

    # 示範用：模擬「同一網址的條款改版」
    @app.get("/demo/terms/rail-refund.html")
    def demo_rail_refund():
        name = "rail-refund.html" if demo_state["rail_version"] == 1 else "rail-refund-v2.html"
        return FileResponse(APP_DIR / "demo" / "terms" / name, media_type="text/html",
                            headers={"Cache-Control": "no-store"})

    @app.get("/demo/api/rail-version")
    def demo_rail_version():
        return demo_state

    @app.post("/demo/api/rail-version")
    def demo_toggle_rail_version():
        demo_state["rail_version"] = 2 if demo_state["rail_version"] == 1 else 1
        return demo_state

    # 卡片繪製程式與擴充功能共用同一份檔案
    @app.get("/static/card.js")
    def card_js():
        return FileResponse(EXTENSION_DIR / "card.js", media_type="text/javascript")

    app.mount("/demo", StaticFiles(directory=APP_DIR / "demo", html=True), name="demo")
    app.mount("/static", StaticFiles(directory=APP_DIR / "static"), name="static")
    return app


# ---------- 輔助函式 ----------


def _site_allowed(db: Session, url: str) -> bool:
    site = db.query(Website).filter_by(domain=domain_of(url)).first()
    return site is None or site.allowed


def _upsert_consent_item(db: Session, site: Website, consent_text: str, requirement: str, documents: list):
    if not consent_text:
        return None
    text_hash = sha256(normalize(consent_text))
    item = db.query(ConsentItem).filter_by(website_id=site.id, text_hash=text_hash).first()
    if item is None:
        item = ConsentItem(website_id=site.id, text_hash=text_hash, consent_text=consent_text[:500])
        db.add(item)
        db.flush()
    item.requirement = requirement
    item.seen_count += 1
    for d in documents:
        if "error" in d:
            continue
        source = db.query(TermsSource).filter_by(url=d["url"]).first()
        if source and not db.get(ConsentItemDocument, (item.id, source.id)):
            db.add(ConsentItemDocument(consent_item_id=item.id, source_id=source.id))
    db.commit()
    return item


def _overview(documents: list[dict]) -> dict:
    partners, groups = [], set()
    for d in documents:
        for f in d.get("fields", []):
            if f["key"] == "partners" and f.get("value") and f["status"] == "value":
                partners += [p for p in f["value"].split("、") if p]
                groups |= {g["name"] for g in f.get("groups", [])}
    return {"document_count": len(documents), "partner_count": len(set(partners)), "groups": sorted(groups)}


def _sources_of(db: Session, version: TermsVersion) -> list[dict]:
    rows = db.query(SourceVersionHistory, TermsSource).join(
        TermsSource, SourceVersionHistory.source_id == TermsSource.id
    ).filter(SourceVersionHistory.version_id == version.id).all()
    return [{"url": s.url, "expired": h.superseded_at is not None} for h, s in rows]


def _snapshot(r: AnalysisResult) -> dict:
    return {"status": r.status, "value": r.value, "quote": r.quote, "confidence": r.confidence}


def _resolve_reports(db: Session, result_id: int, status: str):
    now = datetime.now(timezone.utc)
    db.query(ErrorReport).filter_by(result_id=result_id, status="pending").update(
        {"status": status, "resolved_at": now}
    )


_app = None


def __getattr__(name):
    # 延後建立 app：uvicorn 讀取 app.main:app 時才建立，測試匯入時不會產生資料庫檔案
    global _app
    if name == "app":
        if _app is None:
            _app = create_app()
        return _app
    raise AttributeError(name)
