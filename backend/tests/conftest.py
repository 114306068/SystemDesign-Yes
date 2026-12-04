import re
import sys
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from app.config import Settings  # noqa: E402
from app.main import create_app  # noqa: E402
from app.text_utils import html_to_text  # noqa: E402

DEMO_TERMS = ROOT / "app" / "demo" / "terms"


def demo_doc(name: str) -> dict:
    title, text = html_to_text((DEMO_TERMS / name).read_text(encoding="utf-8"))
    return {"url": f"https://demo.example/terms/{name}", "title": title, "text": text}


def make_client(ai=None, **settings) -> TestClient:
    s = Settings(database_url="sqlite://", admin_token="test-token", **settings)
    return TestClient(create_app(s, ai_analyzer=ai))


@pytest.fixture
def client():
    return make_client()


@pytest.fixture
def admin_headers():
    return {"X-Admin-Token": "test-token"}


class FakeAI:
    """測試用的 AI：依序回傳預先寫好的答案，用來測試驗證與共識機制。"""

    name = "llm:fake"

    def __init__(self, runs):
        import threading

        self.runs = list(runs)
        self.calls = 0
        self._lock = threading.Lock()  # 多次分析會同時發出

    def analyze(self, text, doc_type, fields, doc_type_name=""):
        from app.analyzers.base import FieldAnswer

        with self._lock:
            answers = self.runs[min(self.calls, len(self.runs) - 1)]
            self.calls += 1
        out = []
        for f in fields:
            a = answers.get(f.key, {"status": "not_mentioned"})
            out.append(FieldAnswer(f.key, a["status"], a.get("value"), a.get("quote")))
        return out


def field(card: dict, key: str) -> dict:
    return next(f for f in card["fields"] if f["key"] == key)


def strip_ws(s: str) -> str:
    return re.sub(r"\s+", "", s)
