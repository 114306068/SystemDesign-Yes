package tw.consent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 系統設定（對應 Python 版 app/config.py）。值來自 application.properties，可用環境變數覆寫。
 */
@ConfigurationProperties(prefix = "app")
public class AppSettings {

    private String anthropicApiKey = "";
    private String anthropicModel = "claude-haiku-5-5";
    private String anthropicEffort = "low";
    private int consensusRuns = 2;
    private String timezone = "Asia/Taipei";
    private String adminToken = "admin-demo";
    private int maxQuoteChars = 80;
    private int maxAnalysisChars = 30000;
    private int communityConfirmThreshold = 3;
    private String webDir = "../backend/app";
    private String extensionDir = "../extension";

    public boolean hasApiKey() {
        return anthropicApiKey != null && !anthropicApiKey.isBlank();
    }

    public String getAnthropicApiKey() { return anthropicApiKey; }
    public void setAnthropicApiKey(String v) { anthropicApiKey = v; }
    public String getAnthropicModel() { return anthropicModel; }
    public void setAnthropicModel(String v) { anthropicModel = v; }
    public String getAnthropicEffort() { return anthropicEffort; }
    public void setAnthropicEffort(String v) { anthropicEffort = v; }
    public int getConsensusRuns() { return consensusRuns; }
    public void setConsensusRuns(int v) { consensusRuns = v; }
    public String getTimezone() { return timezone; }
    public void setTimezone(String v) { timezone = v; }
    public String getAdminToken() { return adminToken; }
    public void setAdminToken(String v) { adminToken = v; }
    public int getMaxQuoteChars() { return maxQuoteChars; }
    public void setMaxQuoteChars(int v) { maxQuoteChars = v; }
    public int getMaxAnalysisChars() { return maxAnalysisChars; }
    public void setMaxAnalysisChars(int v) { maxAnalysisChars = v; }
    public int getCommunityConfirmThreshold() { return communityConfirmThreshold; }
    public void setCommunityConfirmThreshold(int v) { communityConfirmThreshold = v; }
    public String getWebDir() { return webDir; }
    public void setWebDir(String v) { webDir = v; }
    public String getExtensionDir() { return extensionDir; }
    public void setExtensionDir(String v) { extensionDir = v; }
}
