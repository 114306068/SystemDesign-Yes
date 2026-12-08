package tw.consent.web;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** API 的請求格式（對應 Python 版 app/schemas.py）。JSON 欄位名稱是 snake_case。 */
public final class Requests {

    private Requests() {}

    public static final int MAX_DOC_CHARS = 200_000;

    public record DocumentIn(
            @NotNull @Size(max = 1024) String url,
            @Size(max = 255) String title,
            @NotNull @Size(max = MAX_DOC_CHARS) String text) {
        public DocumentIn {
            title = title == null ? "" : title;
        }
    }

    public record AnalyzeIn(
            @NotNull @Size(max = 1024) String pageUrl,
            @Size(max = 500) String consentText,
            Boolean domRequired,
            /* 擴充功能觀察到的網頁行為，例如 {"unlocks_submit": true, "has_decline_option": false} */
            Map<String, Boolean> domSignals,
            @Valid @Size(max = 5) List<DocumentIn> documents) {
        public AnalyzeIn {
            consentText = consentText == null ? "" : consentText;
            documents = documents == null ? List.of() : documents;
        }
    }

    public record TryIn(
            @Size(max = 255) String title,
            @NotNull @Size(min = 20, max = MAX_DOC_CHARS) String text,
            @Size(max = 500) String consentText) {
        public TryIn {
            title = title == null ? "" : title;
            consentText = consentText == null ? "" : consentText;
        }
    }

    public record FetchIn(@NotNull @Size(max = 1024) String url) {}

    public record VoteIn(@NotNull @Size(min = 8, max = 64) String deviceId) {}

    public record ReportIn(@Size(max = 64) String deviceId, @Size(max = 1000) String message) {
        public ReportIn {
            message = message == null ? "" : message;
        }
    }

    public record VersionCheckItem(@NotNull String url, @NotNull String contentHash) {}

    public record VersionCheckIn(@NotNull @Valid @Size(max = 500) List<VersionCheckItem> items) {}

    public record ConsentRecordsIn(@NotNull @Size(max = 2000) List<Map<String, Object>> records) {}

    public record CorrectIn(
            @NotNull @Pattern(regexp = "^(yes|no|value|not_mentioned|undetermined)$") String status,
            @Size(max = 255) String value,
            @Size(max = 255) String quote,
            @Size(max = 255) String reason,
            /* 管理員從原網址即時讀取的條款文字；提供時會驗證引文確實存在 */
            @Size(max = MAX_DOC_CHARS) String sourceText) {
        public CorrectIn {
            reason = reason == null ? "" : reason;
        }
    }

    public record FieldToggleIn(@NotNull Boolean enabled) {}

    public record GroupIn(@NotNull @Size(max = 128) String name, @NotNull List<String> members, String sourceUrl,
                          String note) {}

    public record WebsiteIn(@NotNull Boolean allowed) {}
}
