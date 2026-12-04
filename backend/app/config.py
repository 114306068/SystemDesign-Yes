"""系統設定：全部從環境變數讀取，方便在本機、課堂展示與正式環境之間切換。"""
import os
from dataclasses import dataclass


@dataclass(frozen=True)
class Settings:
    # 預設使用 SQLite；要換 MySQL 時設定例如
    # DATABASE_URL=mysql+pymysql://user:pass@localhost/consent
    database_url: str = os.getenv("DATABASE_URL", "sqlite:///./consent.db")

    # 有設定 ANTHROPIC_API_KEY 才會使用 AI 分析，否則只用規則式分析。
    anthropic_api_key: str | None = os.getenv("ANTHROPIC_API_KEY") or None
    anthropic_model: str = os.getenv("ANTHROPIC_MODEL", "claude-haiku-5-5")
    # AI 思考的程度（low／medium／high）。摘錄條款內容不需要深入推理，用 low 比較快也比較便宜。
    anthropic_effort: str = os.getenv("ANTHROPIC_EFFORT", "low")

    # 同一份條款請 AI 分析幾次；答案不一致的欄位會標成「無法判斷」。
    consensus_runs: int = int(os.getenv("CONSENSUS_RUNS", "2"))

    # 卡片上顯示「依據哪一天的版本」時使用的時區
    timezone: str = os.getenv("APP_TIMEZONE", "Asia/Taipei")

    # 管理後台的存取權杖（展示用，正式上線請改成真正的帳號系統）。
    admin_token: str = os.getenv("ADMIN_TOKEN", "admin-demo")

    # 為了著作權的資料最小化：引文最多保存幾個字。
    max_quote_chars: int = int(os.getenv("MAX_QUOTE_CHARS", "80"))

    # 送給 AI 的條款最多幾個字（太長的條款會截斷，截斷部分不會被判斷）。
    max_analysis_chars: int = int(os.getenv("MAX_ANALYSIS_CHARS", "30000"))

    # 使用者確認幾次以上視為「使用者已確認」；回報幾次以上自動排入審核。
    community_confirm_threshold: int = int(os.getenv("COMMUNITY_CONFIRM_THRESHOLD", "3"))
    report_review_threshold: int = int(os.getenv("REPORT_REVIEW_THRESHOLD", "1"))


settings = Settings()
