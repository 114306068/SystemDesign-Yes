# 系統設計與程式的對應

本文件把企劃書中的 DFD、資料設計，對應到實際的程式與資料表，方便報告時說明「設計如何落實到實作」。後端程式在 `backend-java/src/main/java/tw/consent`（Java / Spring Boot）：`web` 只接收請求，業務規則都在 `service`，資料存取在 `repo`。

## DFD 處理程序 → 程式

| DFD 處理程序 | 實作位置 | 說明 |
| --- | --- | --- |
| 1.0 偵測同意情境 | `extension/content.js`：`scan()`、`linksOf()`、`loadDocument()` | 找出含「同意／已閱讀」的勾選框，讀取勾選文字中的條款連結（最多 5 份） |
| 2.0 分析條款 | `backend-java/src/main/java/tw/consent/service/Pipeline.java`：`analyzeDocument()` | 見下方第 1 層 |
| 3.0 產生同意卡片 | `service/ConsentCardService.java`（整合一個勾選框的所有文件）、`service/CardBuilder.java`、`extension/card.js` | 固定欄位、確定程度、原文引文與「在原文中查看」連結 |
| 4.0 管理同意紀錄 | `extension/content.js`：`record()`；`extension/background.js`；`extension/popup.js`；同步到伺服器：`service/ConsentSyncService.java` | 送出時自動記錄、可復原；撤回狀態追蹤；每日檢查改版 |
| 5.0 審核與校正 | `service/ReviewService.java`、`service/ReferenceService.java`、`service/SourceFetcher.java`（API：`web/AdminController.java` 的 `/admin/api/*`）；畫面：`web/static/admin.html` | 待審核清單、即時讀取原文、校正（引文須存在於原文）、修正紀錄 |

### 2.0 分析條款（第 1 層）

| 處理程序 | 實作位置 |
| --- | --- |
| 2.1 正規化與雜湊 | `TextUtils.normalize()`、`contentHash()`、`paragraphHashes()` |
| 2.2 文件分類 | `Classifier.classify()` |
| 2.3 查詢快取 | `Pipeline` 以 `content_hash` 查 `terms_versions`；命中就不呼叫 AI |
| 2.4 AI 逐項分析與驗證 | `ClaudeAnalyzer`（或 `RuleAnalyzer`）→ `Verifier.verify()` → `Verifier.consensus()` |
| 2.5 儲存結果 | 寫入 `terms_versions`、`analysis_results`；更新 `terms_sources` 與 `source_version_history` |

## 資料儲存 → 資料表

| DFD 資料儲存 | 資料表 |
| --- | --- |
| D1 條款分析結果 | `terms_versions`、`terms_sources`、`source_version_history`、`analysis_results`、`result_votes`、`websites`、`consent_items`、`consent_item_documents` |
| D2 參考資料 | `doc_types`、`check_fields`、`corporate_groups` |
| D3 同意紀錄 | 預設存在瀏覽器 `chrome.storage.local`；使用者開啟同步時存入 `consent_record_sync` |
| D4 錯誤回報 | `error_reports`、`correction_logs` |

## 主要關係

- 一個 **同意項目**（勾選框）對多份 **條款來源**（網址）：多對多，經由 `consent_item_documents`。
- 一個 **條款來源** 隨時間有多個 **條款版本**：`source_version_history` 記錄每個版本何時出現、何時被取代（取代後即「已過期」）。
- 一個 **條款版本** 以內容雜湊值識別，可被多個網址共用（同一份條款放在不同網址時只分析一次）。
- 一個 **文件類型** 對多個 **檢查欄位**；一個 **條款版本** × 一個 **檢查欄位** = 一筆 **分析結果**。
- 一筆 **分析結果** 可以有多筆 **錯誤回報**、多筆 **使用者確認**、多筆 **修正紀錄**。

## 狀態

**分析結果的確定程度**（`analysis_results.confidence`）

```
rules／ai（AI 初判、規則判斷）──3 位以上使用者確認──→ community（使用者已確認）
        │                                                  │
        │ 有人回報錯誤 ←─────────────────────────────────────┘
        ↓
   管理員審核 ──→ confirmed（人工已確認）
```

驗證不通過、或多次分析不一致的欄位，`status` 為 `undetermined`，卡片顯示「無法判斷，請看原文」，並自動進入待審核清單。

**條款版本**：同一網址出現新的雜湊值時，舊版本在 `source_version_history.superseded_at` 記下時間，視為已過期。

**同意紀錄**（擴充功能本機）

```
未確認（不確定是否送出，或選擇「每次詢問」）──確認──→ 已同意 ──→ 已申請撤回 ──→ 已撤回
                                                      ↑
                         自動記錄（確定送出）──────────┘     （提示中按「復原」= 刪除紀錄）
```

## API 一覽

| 方法 | 路徑 | 用途 |
| --- | --- | --- |
| POST | `/api/analyze` | 分析一個勾選框背後的條款，回傳十秒卡片 |
| POST | `/api/try` | 網頁版：分析貼上的條款文字 |
| GET | `/api/cards/{content_hash}` | 以雜湊值取得已分析的卡片 |
| POST | `/api/results/{id}/confirm` | 使用者確認「原文確實這樣寫」 |
| POST | `/api/results/{id}/report` | 使用者回報錯誤 |
| POST | `/api/versions/check` | 檢查同意過的條款是否改版 |
| GET／PUT／DELETE | `/api/consents` | 同意紀錄同步（選用） |
| GET | `/admin/api/queue` | 待審核清單 |
| POST | `/admin/api/results/{id}/correct`、`/approve` | 校正、確認 |
| GET | `/admin/api/sources/text?url=` | 即時讀取原網址的條款（不儲存） |
| PUT | `/admin/api/fields/{key}`、`/admin/api/websites/{domain}` | 停用欄位、設定網站是否支援 |

啟動伺服器後，http://localhost:8000/docs 有完整的互動式 API 文件。
