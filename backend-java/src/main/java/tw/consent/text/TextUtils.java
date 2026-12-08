package tw.consent.text;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeVisitor;

/** 條款文字的正規化、雜湊與定位工具（DFD 2.1）。 */
public final class TextUtils {

    private TextUtils() {}

    /** 引文在原文中的位置：[start, end) */
    public record Span(int start, int end) {
        public boolean overlaps(Span other) {
            return start < other.end && other.start < end;
        }
    }

    // 會隨時間改變、但不代表條款內容改變的行（例如「最後更新日期」），計算雜湊前先移除
    private static final Pattern VOLATILE_LINE = Pattern.compile(
            "^\\s*(最後更新|最近更新|更新日期|修訂日期|列印日期|列印時間|瀏覽人次|Last updated|Updated on).*$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.MULTILINE | Pattern.UNICODE_CHARACTER_CLASS);
    /** 看不見的控制字元與零寬字元（有些網頁原始碼夾帶 NUL）：複製貼上時瀏覽器會丟掉，讀網頁時要自己清掉，
     *  否則 AI 引用的句子對不上原文、驗證不過 */
    private static final Pattern INVISIBLE = Pattern.compile("[\\p{Cc}&&[^\\n\\t]]|[\\u200B-\\u200D\\u2060\\uFEFF]");
    private static final Pattern SPACES = Pattern.compile("[ \\t\u3000\u00a0]+");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[。；！？!?;])|\\n");

    /** 把條款文字整理成穩定的形式：全形半形統一、去掉多餘空白與會變動的日期行。 */
    public static String normalize(String text) {
        String t = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC);
        t = t.replace("\r\n", "\n").replace("\r", "\n");
        t = INVISIBLE.matcher(t).replaceAll("");
        t = VOLATILE_LINE.matcher(t).replaceAll("");
        t = SPACES.matcher(t).replaceAll(" ");
        StringBuilder out = new StringBuilder();
        for (String line : t.split("\n", -1)) {
            String s = line.strip();
            if (!s.isEmpty()) {
                if (!out.isEmpty()) {
                    out.append('\n');
                }
                out.append(s);
            }
        }
        return out.toString().strip();
    }

    public static String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String contentHash(String normalized) {
        return sha256(normalized);
    }

    public static List<String> paragraphs(String normalized) {
        return Arrays.stream(normalized.split("\n")).filter(p -> !p.isBlank()).toList();
    }

    public static List<String> paragraphHashes(String normalized) {
        return paragraphs(normalized).stream().map(p -> sha256(p).substring(0, 16)).toList();
    }

    public static List<String> sentences(String normalized) {
        return Arrays.stream(SENTENCE_END.split(normalized)).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    /** 與 Python 的 str.isspace() 相同：包含全形空白與不換行空白。 */
    public static boolean isSpace(char ch) {
        return Character.isWhitespace(ch) || Character.isSpaceChar(ch);
    }

    /** 去掉所有空白，用於比對引文（AI 常會多加或少加空白）。 */
    public static String compact(String text) {
        String t = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (!isSpace(ch)) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /**
     * 回傳引文在正規化原文中的位置；找不到則回傳 null。
     * 比對時忽略空白與全形半形差異，但回傳的是正規化原文中的真實位置。
     */
    public static Span locate(String quote, String normalized) {
        String target = compact(quote);
        if (target.isEmpty()) {
            return null;
        }
        int[] indexMap = new int[normalized.length()];
        StringBuilder haystack = new StringBuilder(normalized.length());
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            if (!isSpace(ch)) {
                indexMap[haystack.length()] = i;
                haystack.append(ch);
            }
        }
        int pos = haystack.indexOf(target);
        if (pos < 0) {
            return null;
        }
        return new Span(indexMap[pos], indexMap[pos + target.length() - 1] + 1);
    }

    private static final Pattern ELLIPSIS = Pattern.compile("…+|\\.{3,}|⋯+");
    private static final String EDGE_MARKS = "「」『』\"'“”‘’()（）[]【】,，。.;；:： ";

    public static Span locateQuote(String quote, String normalized) {
        return locateQuote(quote, normalized, 300);
    }

    /**
     * 比 locate 寬鬆一點的引文定位：容許 AI 在引文前後加上引號，或用省略號跳過中間的字。
     * 省略號隔開的每一段都必須逐字出現在原文、依序排列，而且整段不超過 maxSpan 個字，
     * 所以仍然是原文中真實存在的內容。
     */
    public static Span locateQuote(String quote, String normalized, int maxSpan) {
        Span span = locate(quote, normalized);
        if (span != null) {
            return span;
        }
        List<String> pieces = new ArrayList<>();
        for (String p : ELLIPSIS.split(quote == null ? "" : quote, -1)) {
            String piece = stripChars(p, EDGE_MARKS);
            if (!compact(piece).isEmpty()) {
                pieces.add(piece);
            }
        }
        if (pieces.isEmpty()) {
            return null;
        }
        Integer start = null;
        int end = 0;
        int offset = 0;
        for (String piece : pieces) {
            Span found = locate(piece, normalized.substring(offset));
            if (found == null) {
                return null;
            }
            int s = found.start() + offset;
            int e = found.end() + offset;
            if (start == null) {
                start = s;
            }
            end = e;
            offset = e;
        }
        if (end - start > maxSpan) {
            return null;
        }
        return new Span(start, end);
    }

    private static String stripChars(String s, String chars) {
        int lo = 0;
        int hi = s.length();
        while (lo < hi && chars.indexOf(s.charAt(lo)) >= 0) {
            lo++;
        }
        while (hi > lo && chars.indexOf(s.charAt(hi - 1)) >= 0) {
            hi--;
        }
        return s.substring(lo, hi);
    }

    private static final Pattern DIGITS = Pattern.compile("\\d+(?:[.,]\\d+)*");

    /** 文字中出現的所有數字（去掉千分位逗號）。 */
    public static List<String> numbersIn(String text) {
        String t = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC);
        List<String> out = new ArrayList<>();
        Matcher m = DIGITS.matcher(t);
        while (m.find()) {
            out.add(m.group().replace(",", ""));
        }
        return out;
    }

    /** 最多保留前 max 個字（不加省略號）；null 維持 null。資料庫欄位有長度限制時使用。 */
    public static String truncate(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }

    public static String shorten(String text, int limit) {
        String t = text == null ? "" : text.strip();
        return t.length() <= limit ? t : t.substring(0, limit - 1) + "…";
    }

    // ---------- HTML 轉純文字 ----------

    /** 標題與純文字 */
    public record HtmlText(String title, String text) {}

    private static final Set<String> SKIP = Set.of("script", "style", "noscript", "nav", "header", "footer", "form",
            "input", "select", "textarea", "button", "svg", "iframe", "head");
    private static final Set<String> BLOCK = Set.of("p", "div", "li", "h1", "h2", "h3", "h4", "h5", "h6", "tr", "br",
            "section", "article", "table", "ul", "ol", "dd", "dt", "blockquote");

    /** 把 HTML 轉成純文字：略過腳本、導覽列、表單等非條款內容，區塊元素換行。 */
    public static HtmlText htmlToText(String html) {
        Document doc = Jsoup.parse(html == null ? "" : html);
        StringBuilder parts = new StringBuilder();
        doc.body().traverse(new NodeVisitor() {
            int skipDepth = 0;

            @Override
            public void head(Node node, int depth) {
                if (node instanceof Element el) {
                    String tag = el.normalName();
                    if (SKIP.contains(tag)) {
                        skipDepth++;
                    } else if (BLOCK.contains(tag)) {
                        parts.append('\n');
                    }
                } else if (node instanceof TextNode tn && skipDepth == 0) {
                    parts.append(tn.getWholeText());
                }
            }

            @Override
            public void tail(Node node, int depth) {
                if (node instanceof Element el) {
                    String tag = el.normalName();
                    if (SKIP.contains(tag)) {
                        skipDepth--;
                    } else if (BLOCK.contains(tag) && !"br".equals(tag)) {
                        parts.append('\n');
                    }
                }
            }
        });
        return new HtmlText(doc.title().strip(), parts.toString());
    }
}
