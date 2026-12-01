from pydantic import BaseModel, Field

MAX_DOC_CHARS = 200_000


class DocumentIn(BaseModel):
    url: str = Field(max_length=1024)
    title: str = Field(default="", max_length=255)
    text: str = Field(max_length=MAX_DOC_CHARS)


class AnalyzeIn(BaseModel):
    page_url: str = Field(max_length=1024)
    consent_text: str = Field(default="", max_length=500)
    dom_required: bool | None = None
    # 擴充功能觀察到的網頁行為，例如 {"unlocks_submit": true, "has_decline_option": false}
    dom_signals: dict[str, bool] | None = None
    documents: list[DocumentIn] = Field(default_factory=list, max_length=5)


class TryIn(BaseModel):
    title: str = Field(default="", max_length=255)
    text: str = Field(min_length=20, max_length=MAX_DOC_CHARS)
    consent_text: str = Field(default="", max_length=500)


class VoteIn(BaseModel):
    device_id: str = Field(min_length=8, max_length=64)


class ReportIn(BaseModel):
    device_id: str | None = Field(default=None, max_length=64)
    message: str = Field(default="", max_length=1000)


class VersionCheckItem(BaseModel):
    url: str
    content_hash: str


class VersionCheckIn(BaseModel):
    items: list[VersionCheckItem] = Field(max_length=500)


class ConsentRecordsIn(BaseModel):
    records: list[dict] = Field(max_length=2000)


class CorrectIn(BaseModel):
    status: str = Field(pattern="^(yes|no|value|not_mentioned|undetermined)$")
    value: str | None = Field(default=None, max_length=255)
    quote: str | None = Field(default=None, max_length=255)
    reason: str = Field(default="", max_length=255)
    # 管理員從原網址即時讀取的條款文字；提供時會驗證引文確實存在
    source_text: str | None = Field(default=None, max_length=MAX_DOC_CHARS)


class FieldToggleIn(BaseModel):
    enabled: bool


class GroupIn(BaseModel):
    name: str = Field(max_length=128)
    members: list[str]
    source_url: str | None = None
    note: str | None = None


class WebsiteIn(BaseModel):
    allowed: bool
