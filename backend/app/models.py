"""資料模型（對應企劃書第七節的 ERD）。

設計原則：只存分析結果，不存條款全文。
- TermsVersion 以「正規化後內容的 SHA-256」識別同一份條款，作為快取鍵。
- 分析結果只保存短引文（最多 MAX_QUOTE_CHARS 字）與其在原文中的位置。
"""
from datetime import datetime, timezone

from sqlalchemy import (
    JSON,
    Boolean,
    DateTime,
    ForeignKey,
    Integer,
    String,
    Text,
    UniqueConstraint,
)
from sqlalchemy.orm import Mapped, mapped_column, relationship

from .db import Base


def utcnow() -> datetime:
    return datetime.now(timezone.utc)


# ---------- 參考資料（D2） ----------


class DocType(Base):
    """文件類型：交易／退款、個資、共同行銷、會員。"""

    __tablename__ = "doc_types"
    key: Mapped[str] = mapped_column(String(32), primary_key=True)
    name: Mapped[str] = mapped_column(String(64))
    keywords: Mapped[list] = mapped_column(JSON, default=list)
    fields: Mapped[list["CheckField"]] = relationship(
        back_populates="doc_type", order_by="CheckField.sort_order"
    )


class CheckField(Base):
    """各文件類型的檢查欄位，也就是十秒卡片要回答的問題。"""

    __tablename__ = "check_fields"
    key: Mapped[str] = mapped_column(String(48), primary_key=True)
    doc_type_key: Mapped[str] = mapped_column(ForeignKey("doc_types.key"))
    label: Mapped[str] = mapped_column(String(64))
    question: Mapped[str] = mapped_column(String(255))
    # yesno：回答是／否；value：一個值（金額、期限）；text：一段簡短描述；list：名單
    kind: Mapped[str] = mapped_column(String(16))
    # 數字欄位會額外用規則交叉比對
    numeric: Mapped[bool] = mapped_column(Boolean, default=False)
    sort_order: Mapped[int] = mapped_column(Integer, default=0)
    enabled: Mapped[bool] = mapped_column(Boolean, default=True)
    doc_type: Mapped[DocType] = relationship(back_populates="fields")


class CorporateGroup(Base):
    """企業集團資料，用來把共同行銷的分享對象對應到集團。"""

    __tablename__ = "corporate_groups"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    name: Mapped[str] = mapped_column(String(128), unique=True)
    members: Mapped[list] = mapped_column(JSON, default=list)
    source_url: Mapped[str | None] = mapped_column(String(512), nullable=True)
    note: Mapped[str | None] = mapped_column(String(255), nullable=True)


# ---------- 條款與分析結果（D1） ----------


class Website(Base):
    __tablename__ = "websites"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    domain: Mapped[str] = mapped_column(String(255), unique=True)
    # 網站明確禁止自動化存取時設為 False，系統就不支援這個網站
    allowed: Mapped[bool] = mapped_column(Boolean, default=True)


class ConsentItem(Base):
    """頁面上的一個同意勾選框。一個勾選框可以綁多份條款文件。"""

    __tablename__ = "consent_items"
    __table_args__ = (UniqueConstraint("website_id", "text_hash"),)
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    website_id: Mapped[int] = mapped_column(ForeignKey("websites.id"))
    text_hash: Mapped[str] = mapped_column(String(64))
    consent_text: Mapped[str] = mapped_column(String(500))
    requirement: Mapped[str] = mapped_column(String(16), default="unknown")
    seen_count: Mapped[int] = mapped_column(Integer, default=0)
    documents: Mapped[list["TermsSource"]] = relationship(secondary="consent_item_documents")


class ConsentItemDocument(Base):
    __tablename__ = "consent_item_documents"
    consent_item_id: Mapped[int] = mapped_column(ForeignKey("consent_items.id"), primary_key=True)
    source_id: Mapped[int] = mapped_column(ForeignKey("terms_sources.id"), primary_key=True)


class TermsVersion(Base):
    """一份條款的一個版本。以內容雜湊值作為快取鍵，不存全文。"""

    __tablename__ = "terms_versions"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    content_hash: Mapped[str] = mapped_column(String(64), unique=True, index=True)
    doc_type_key: Mapped[str] = mapped_column(ForeignKey("doc_types.key"))
    title: Mapped[str] = mapped_column(String(255), default="")
    paragraph_hashes: Mapped[list] = mapped_column(JSON, default=list)
    char_count: Mapped[int] = mapped_column(Integer, default=0)
    truncated: Mapped[bool] = mapped_column(Boolean, default=False)
    analyzer: Mapped[str] = mapped_column(String(64), default="rules")
    hits: Mapped[int] = mapped_column(Integer, default=0)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utcnow)
    results: Mapped[list["AnalysisResult"]] = relationship(
        back_populates="version", cascade="all, delete-orphan"
    )


class TermsSource(Base):
    """一個條款網址。網址固定，但內容（版本）可能改變。"""

    __tablename__ = "terms_sources"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    url: Mapped[str] = mapped_column(String(1024), unique=True)
    website_id: Mapped[int] = mapped_column(ForeignKey("websites.id"))
    current_version_id: Mapped[int | None] = mapped_column(
        ForeignKey("terms_versions.id"), nullable=True
    )
    last_seen: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utcnow)
    current_version: Mapped[TermsVersion | None] = relationship()


class SourceVersionHistory(Base):
    """網址與版本的歷史，用來判斷某個版本是否「已過期」。"""

    __tablename__ = "source_version_history"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    source_id: Mapped[int] = mapped_column(ForeignKey("terms_sources.id"), index=True)
    version_id: Mapped[int] = mapped_column(ForeignKey("terms_versions.id"))
    first_seen: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utcnow)
    superseded_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class AnalysisResult(Base):
    """某版本 × 某檢查欄位的判斷結果。"""

    __tablename__ = "analysis_results"
    __table_args__ = (UniqueConstraint("version_id", "field_key"),)
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    version_id: Mapped[int] = mapped_column(ForeignKey("terms_versions.id"), index=True)
    field_key: Mapped[str] = mapped_column(ForeignKey("check_fields.key"))
    # yes / no / value / not_mentioned / undetermined
    status: Mapped[str] = mapped_column(String(16))
    value: Mapped[str | None] = mapped_column(String(255), nullable=True)
    quote: Mapped[str | None] = mapped_column(String(255), nullable=True)
    quote_start: Mapped[int | None] = mapped_column(Integer, nullable=True)
    # ai：AI 初判；rules：規則判斷；community：使用者已確認；confirmed：人工已確認
    confidence: Mapped[str] = mapped_column(String(16), default="ai")
    # 被判定為「無法判斷」時的原因，給管理員看
    note: Mapped[str | None] = mapped_column(String(255), nullable=True)
    confirm_votes: Mapped[int] = mapped_column(Integer, default=0)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utcnow)
    version: Mapped[TermsVersion] = relationship(back_populates="results")
    field: Mapped[CheckField] = relationship()


class ResultVote(Base):
    """使用者點「原文確實這樣寫」。每個裝置對每個結果只算一次。"""

    __tablename__ = "result_votes"
    __table_args__ = (UniqueConstraint("result_id", "device_id"),)
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    result_id: Mapped[int] = mapped_column(ForeignKey("analysis_results.id"))
    device_id: Mapped[str] = mapped_column(String(64))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utcnow)


# ---------- 錯誤回報（D4）與修正紀錄 ----------


class ErrorReport(Base):
    __tablename__ = "error_reports"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    result_id: Mapped[int] = mapped_column(ForeignKey("analysis_results.id"), index=True)
    device_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    message: Mapped[str] = mapped_column(Text, default="")
    # pending：待審核；corrected：已校正；rejected：不成立
    status: Mapped[str] = mapped_column(String(16), default="pending")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utcnow)
    resolved_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    result: Mapped[AnalysisResult] = relationship()


class CorrectionLog(Base):
    """每一次人工校正都留下紀錄（合理注意義務的證明）。"""

    __tablename__ = "correction_logs"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    result_id: Mapped[int] = mapped_column(ForeignKey("analysis_results.id"), index=True)
    before: Mapped[dict] = mapped_column(JSON)
    after: Mapped[dict] = mapped_column(JSON)
    reason: Mapped[str] = mapped_column(String(255), default="")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utcnow)


# ---------- 同意紀錄（D3，選擇性同步） ----------


class ConsentRecordSync(Base):
    """使用者開啟「同步」時才會上傳。預設同意紀錄只存在瀏覽器本機。"""

    __tablename__ = "consent_record_sync"
    __table_args__ = (UniqueConstraint("device_id", "record_id"),)
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    device_id: Mapped[str] = mapped_column(String(64), index=True)
    record_id: Mapped[str] = mapped_column(String(64))
    data: Mapped[dict] = mapped_column(JSON)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utcnow)
