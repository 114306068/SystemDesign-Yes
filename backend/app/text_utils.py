"""條款文字的正規化、雜湊與定位工具（DFD 2.1）。"""
import hashlib
import re
import unicodedata
from html.parser import HTMLParser

# 會隨時間改變、但不代表條款內容改變的行（例如「最後更新日期」），計算雜湊前先移除
_VOLATILE_LINE = re.compile(
    r"^\s*(最後更新|最近更新|更新日期|修訂日期|列印日期|列印時間|瀏覽人次|Last updated|Updated on).*$",
    re.IGNORECASE | re.MULTILINE,
)
_SPACES = re.compile(r"[ \t　\xa0]+")
_BLANK_LINES = re.compile(r"\n\s*\n+")
_SENTENCE_END = re.compile(r"(?<=[。；！？!?;])|\n")
_WS = re.compile(r"\s+")


def normalize(text: str) -> str:
    """把條款文字整理成穩定的形式：全形半形統一、去掉多餘空白與會變動的日期行。"""
    text = unicodedata.normalize("NFKC", text or "")
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    text = _VOLATILE_LINE.sub("", text)
    text = _SPACES.sub(" ", text)
    lines = [line.strip() for line in text.split("\n")]
    text = "\n".join(line for line in lines if line)
    text = _BLANK_LINES.sub("\n", text)
    return text.strip()


def sha256(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def content_hash(normalized: str) -> str:
    return sha256(normalized)


def paragraphs(normalized: str) -> list[str]:
    return [p for p in normalized.split("\n") if p.strip()]


def paragraph_hashes(normalized: str) -> list[str]:
    return [sha256(p)[:16] for p in paragraphs(normalized)]


def sentences(normalized: str) -> list[str]:
    parts = _SENTENCE_END.split(normalized)
    return [s.strip() for s in parts if s and s.strip()]


def compact(text: str) -> str:
    """去掉所有空白，用於比對引文（AI 常會多加或少加空白）。"""
    return _WS.sub("", unicodedata.normalize("NFKC", text or ""))


def locate(quote: str, normalized: str) -> tuple[int, int] | None:
    """回傳引文在正規化原文中的 (起, 迄) 位置；找不到則回傳 None。

    比對時忽略空白與全形半形差異，但回傳的是正規化原文中的真實位置。
    """
    target = compact(quote)
    if not target:
        return None
    index_map: list[int] = []
    chars: list[str] = []
    for i, ch in enumerate(normalized):
        if not ch.isspace():
            chars.append(ch)
            index_map.append(i)
    haystack = "".join(chars)
    pos = haystack.find(target)
    if pos < 0:
        return None
    return index_map[pos], index_map[pos + len(target) - 1] + 1


_ELLIPSIS = re.compile(r"…+|\.{3,}|⋯+")
_EDGE_MARKS = "「」『』\"'“”‘’()（）[]【】,，。.;；:："


def locate_quote(quote: str, normalized: str, max_span: int = 300) -> tuple[int, int] | None:
    """比 locate 寬鬆一點的引文定位：容許 AI 在引文前後加上引號，或用省略號跳過中間的字。

    省略號隔開的每一段都必須逐字出現在原文、依序排列，而且整段不超過 max_span 個字，
    所以仍然是原文中真實存在的內容。
    """
    span = locate(quote, normalized)
    if span is not None:
        return span
    pieces = [p.strip(_EDGE_MARKS + " ") for p in _ELLIPSIS.split(quote or "")]
    pieces = [p for p in pieces if compact(p)]
    if not pieces:
        return None
    start = end = None
    offset = 0
    for piece in pieces:
        found = locate(piece, normalized[offset:])
        if found is None:
            return None
        s, e = found[0] + offset, found[1] + offset
        if start is None:
            start = s
        end = e
        offset = e
    if end - start > max_span:
        return None
    return start, end


_DIGITS = re.compile(r"\d+(?:[.,]\d+)*")


def numbers_in(text: str) -> list[str]:
    return [n.replace(",", "") for n in _DIGITS.findall(unicodedata.normalize("NFKC", text or ""))]


class _TextExtractor(HTMLParser):
    """把 HTML 轉成純文字：略過腳本、導覽列、表單等非條款內容，區塊元素換行。"""

    SKIP = {"script", "style", "noscript", "nav", "header", "footer", "form", "input",
            "select", "textarea", "button", "svg", "iframe", "head"}
    BLOCK = {"p", "div", "li", "h1", "h2", "h3", "h4", "h5", "h6", "tr", "br", "section",
             "article", "table", "ul", "ol", "dd", "dt", "blockquote"}

    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.parts: list[str] = []
        self.skip_depth = 0
        self.title = ""
        self._in_title = False

    def handle_starttag(self, tag, attrs):
        if tag == "title":
            self._in_title = True
        if tag in self.SKIP:
            self.skip_depth += 1
        elif tag in self.BLOCK:
            self.parts.append("\n")

    def handle_endtag(self, tag):
        if tag == "title":
            self._in_title = False
        if tag in self.SKIP and self.skip_depth:
            self.skip_depth -= 1
        elif tag in self.BLOCK:
            self.parts.append("\n")

    def handle_data(self, data):
        if self._in_title:
            self.title += data
            return
        if not self.skip_depth:
            self.parts.append(data)


def html_to_text(html: str) -> tuple[str, str]:
    """回傳 (標題, 純文字)。"""
    parser = _TextExtractor()
    parser.feed(html)
    return parser.title.strip(), "".join(parser.parts)


def shorten(text: str, limit: int) -> str:
    text = (text or "").strip()
    return text if len(text) <= limit else text[: limit - 1] + "…"
