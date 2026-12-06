# 同意前十秒

**在按下任何「我同意」之前，十秒看懂你同意了什麼。**

系統分析與設計課程專案。瀏覽器擴充功能會在網頁的「我已閱讀並同意」勾選框旁邊，顯示一張固定格式的「十秒卡片」：這是必要同意還是可以不勾、包含幾份文件、每份文件的重點，以及每個重點在原文的哪裡。送出表單時，系統會自動把這次同意記進「我的同意紀錄」，之後條款改版也會通知你。

| 十秒卡片（一個勾選綁兩份文件） | 共同行銷：分享對象與撤回方式 |
| --- | --- |
| ![訂票頁面的十秒卡片](docs/images/card-rail.png) | ![共同行銷條款的十秒卡片](docs/images/card-joint-marketing.png) |

| 我的同意紀錄（含改版通知） | 管理後台 |
| --- | --- |
| ![同意紀錄](docs/images/popup-records.png) | ![管理後台](docs/images/admin.png) |

> 示範網站中的業者與條款全部是虛構的。本工具只摘錄條款內容，不構成法律意見。

## 快速開始

需要 Python 3.11 以上與 Chrome（或 Edge 等 Chromium 瀏覽器）。

```bash
cd backend
python -m venv .venv
# Windows：.venv\Scripts\activate　macOS／Linux：source .venv/bin/activate
pip install -r requirements.txt
uvicorn app.main:app --reload
```

打開 http://localhost:8000 可以看到首頁，裡面有示範網站、網頁版與管理後台的入口。

**安裝擴充功能**

1. Chrome 網址列輸入 `chrome://extensions`
2. 開啟右上角的「開發人員模式」
3. 按「載入未封裝項目」，選擇專案裡的 `extension` 資料夾
4. 打開 http://localhost:8000/demo/ ，進入任一情境，勾選「我同意」

擴充功能預設連到雲端版後端 `https://consent-ten-seconds-i472.onrender.com`。在本機開發時，到擴充功能的「設定」分頁把後端網址改成 `http://localhost:8000`。

## Java 版後端（backend-java）

後端另外有一份用 **Java 21 + Spring Boot** 寫的版本，功能、API 與 Python 版完全相同，擴充功能、網頁版、管理後台都不用改。兩個版本擇一啟動即可（都使用 8000 埠）；雲端部署目前仍是 Python 版。

需要 JDK 21 以上，不需要另外安裝 Maven（專案附 Maven Wrapper）：

```bash
cd backend-java
./mvnw spring-boot:run      # Windows：mvnw.cmd spring-boot:run
```

打開 http://localhost:8000 ，其餘操作與 Python 版相同；API 互動式說明在 http://localhost:8000/docs 。

```bash
./mvnw test                                                  # 61 項自動測試（對應 Python 版的測試）
./mvnw -q spring-boot:run -Dspring-boot.run.arguments=evaluate          # 測試集準確率
./mvnw -q spring-boot:run -Dspring-boot.run.arguments="evaluate --llm"  # 評估 AI 分析（需設定金鑰）
```

環境變數與 Python 版相同（`ANTHROPIC_API_KEY`、`ANTHROPIC_MODEL`、`CONSENSUS_RUNS`、`ANTHROPIC_EFFORT`、`ADMIN_TOKEN`、`APP_TIMEZONE`、`MAX_QUOTE_CHARS`），只有資料庫網址改用 JDBC 格式：預設 `jdbc:sqlite:consent.db`，改用 MySQL 時設定 `DATABASE_URL=jdbc:mysql://localhost:3306/consent`、`DATABASE_USER`、`DATABASE_PASSWORD`（驅動程式已內含）。

首頁、示範網站與 `card.js` 直接讀取 `backend/app` 與 `extension` 裡的檔案，不另外複製一份，所以修改頁面時兩個版本會一起更新。測試集也共用 `backend/tests/goldset`。

Python 與 Java 程式的對應：

| Python（backend/app） | Java（backend-java/src/main/java/tw/consent） |
| --- | --- |
| `main.py` | `web/ApiController`、`web/AdminController`、`web/PageController` |
| `pipeline.py` | `service/Pipeline` |
| `text_utils.py` | `text/TextUtils` |
| `classifier.py` | `analysis/Classifier` |
| `verifier.py` | `analysis/Verifier` |
| `analyzers/rules.py` | `analysis/RuleAnalyzer`、`analysis/RequirementDetector` |
| `analyzers/llm.py` | `analysis/ClaudeAnalyzer`（官方 Anthropic Java SDK） |
| `models.py` | `model/*`（JPA 實體，一個資料表一個類別）、`repo/*` |
| `schemas.py` | `web/Requests` |
| `seed.py` | `service/ReferenceData` |
| `config.py` | `config/AppSettings`、`src/main/resources/application.properties` |
| `scripts/evaluate.py` | `tools/Evaluate` |

和 Python 版的行為差異：Java 版先完成 AI 分析，才開啟資料庫交易一次寫入，分析時不會鎖住 SQLite，AI 失敗時資料庫完全不變；網頁版（`/api/try`）AI 失敗時回傳 502 與錯誤說明，而不是 500。

## 展示流程建議

1. **情境一（訂票）**：勾選後卡片自動出現，顯示「必要同意」與 2 份文件。點「手續費」那一列展開原文引文，再點「在原文中查看」，會直接跳到條款原文的那一句並標示出來。
2. **情境二（信用卡）**：共同行銷條款顯示「選擇性同意」、5 家分享對象、撤回方式，以及條款中提到的好處（中立呈現）。
3. 按「送出申請」，左下角出現「已記錄同意［復原］」；打開擴充功能圖示，就能在「我的同意紀錄」看到這兩筆。
4. **條款改版**：回到示範網站首頁按「切換版本」，再開一次訂票頁，卡片會標示「這份條款已更新：手續費 20 元 → 30 元」。接著在同意紀錄按「立即檢查條款是否改版」，你當時同意的那筆紀錄也會出現改版提醒。
5. **錯誤回報與校正**：在卡片上按「回報錯誤」，再到 http://localhost:8000/admin （權杖預設 `admin-demo`）處理回報。
6. **網頁版**：沒裝擴充功能時，到 http://localhost:8000/try 貼上條款文字。

## 系統架構

```
[瀏覽器擴充功能] ──→ [後端 API（FastAPI）] ──→ [分析模組] ──→ [AI 分析服務（選用）]
  偵測同意勾選框          │                        正規化與雜湊
  顯示十秒卡片            │                        查快取，未命中才分析
  我的同意紀錄（本機）    │                        引文與數字驗證
                          ├──→ [資料庫（SQLite／MySQL）]
[管理後台] ───────────────┘       條款版本與分析結果、參考資料、錯誤回報
```

與企劃書 DFD 的對應，以及資料表設計，請看 [docs/architecture.md](docs/architecture.md)。

## AI 分析的設定

沒有設定金鑰時，系統只用**規則式分析**，離線也能完整展示。要使用 Claude：

```bash
export ANTHROPIC_API_KEY=你的金鑰          # Windows PowerShell：$env:ANTHROPIC_API_KEY="..."
export ANTHROPIC_MODEL=claude-haiku-5-5    # 選填，預設值
export CONSENSUS_RUNS=2                    # 每份條款分析幾次取共識，預設 2
export ANTHROPIC_EFFORT=low                # AI 思考程度 low／medium／high，預設 low（較快）
uvicorn app.main:app --reload
```

其他環境變數：`DATABASE_URL`（預設 `sqlite:///./consent.db`）、`ADMIN_TOKEN`（預設 `admin-demo`）、`APP_TIMEZONE`（預設 `Asia/Taipei`）、`MAX_QUOTE_CHARS`（引文最多保存幾個字，預設 80）。

改用 MySQL：`pip install pymysql`，再設定 `DATABASE_URL=mysql+pymysql://使用者:密碼@localhost/consent`。

## 部署到雲端（Render）

repo 根目錄的 `render.yaml` 已經寫好設定，適合課堂展示（免費方案）。

1. 到 [Render](https://render.com) 用 GitHub 帳號登入。
2. 選 **New → Blueprint**，選這個 repo 和要部署的分支，按 **Apply**。Render 會依 `render.yaml` 安裝套件並啟動後端。
3. 部署完成後會得到一個網址，例如 `https://consent-ten-seconds.onrender.com`。打開 `/api/health` 看到 `{"ok":true,...}` 就成功了。
4. **管理後台權杖**：到服務的 **Environment** 頁面查看自動產生的 `ADMIN_TOKEN`（公開網址不使用預設的 `admin-demo`）。
5. **AI 分析（選填）**：在 **Environment** 填入 `ANTHROPIC_API_KEY`。網址是公開的，任何人都能呼叫分析 API，建議先在 Anthropic Console 設定每月花費上限，展示結束後再把金鑰移除。
6. **擴充功能**：預設已經連到 `https://consent-ten-seconds-i472.onrender.com`。如果 Render 給的網址不同，改 `extension/background.js` 的 `serverUrl`，或在擴充功能的「設定」分頁修改。

免費方案的限制：

- 閒置約 15 分鐘會休眠，下一次請求要等幾十秒喚醒。展示前先打開一次網址把服務叫醒。
- 資料存在 SQLite 檔案，**休眠、重新啟動或重新部署後會清空**，示範資料會自動重建，但分析快取、錯誤回報、同步的同意紀錄都會消失。要長期保留資料，請改接雲端 MySQL 並設定 `DATABASE_URL`。
- push 到部署的分支後會自動重新部署。

## 怎麼降低 AI 出錯

免責聲明擋不住錯誤，所以系統的設計是讓錯誤**很少、看得出來、影響有限**：

| 層次 | 做法 | 程式位置 |
| --- | --- | --- |
| 讓 AI 難以出錯 | 只能填固定欄位、只能回答「是／否／數值／條款未提及／無法判斷」 | `analyzers/llm.py` |
| | 每個答案都要附原文引文，程式檢查引文是否**逐字**存在於條款中 | `verifier.py` |
| | 答案中的每個數字都必須出現在引文裡，擋掉捏造的金額與期限 | `verifier.py` |
| | 金額、期限另外用規則抓一次，和 AI 不一致就不顯示 | `verifier.py`、`analyzers/rules.py` |
| 讓 AI 知道自己不確定 | 同一份條款同時分析多次，答案互相矛盾的欄位顯示「無法判斷，請看原文」；其中一次和規則一致，或只是另一次漏看（是／否題除外），仍採用已通過原文驗證的答案 | `verifier.consensus` |
| 人力只花在需要的地方 | 管理後台只列出「無法判斷」與「有人回報」的欄位，依使用次數排序 | `/admin/api/queue` |
| | 快取：審核一次，所有使用者受惠 | `pipeline.py` |
| | 條款改版時，引文一字未改的人工確認結果直接沿用 | `pipeline._carry_over_confirmed` |
| | 使用者按「原文確實這樣寫」，3 人以上確認標為「使用者已確認」 | `/api/results/{id}/confirm` |
| | 準確率不夠的欄位可以在後台停用 | `/admin/api/fields/{key}` |

卡片上每一欄都標示確定程度：人工已確認、使用者已確認、AI 初判、規則判斷、無法判斷。

## 法律與隱私的設計原則

依企劃書的法律可行性分析實作（以下為設計原則，不構成法律意見）：

- **不存條款全文**：資料庫只存內容雜湊值、段落雜湊值、分析結果，以及最多 80 字的短引文。快取比對靠雜湊值，不需要全文。需要看全文時，連回原網址。
- **只在使用者瀏覽時讀取**：不做主動爬蟲。擴充功能只讀取勾選框旁邊連結的條款頁（最多 5 份，一份一份讀）。
- **遵守 robots.txt**，讀取時不帶 Cookie，不繞過登入或驗證機制；網站可在後台設為不支援。
- **不讀取表單內容**：擴充功能只讀條款文字，不讀使用者填寫的姓名、電話等資料。
- **同意紀錄預設只存在本機瀏覽器**，使用者主動開啟同步才上傳，並可隨時刪除伺服器上的副本。
- **只描述、不建議**：卡片不寫「建議不要勾」，也不用「危險」等字眼；共同行銷條款會同時列出條款提到的好處。
- **絕不代替使用者勾選**。

## 測試與評估

```bash
cd backend
python -m pytest            # 53 項自動測試
python scripts/evaluate.py  # 用人工標註的測試集計算每個欄位的準確率
python scripts/evaluate.py --llm   # 評估 AI 分析（需設定金鑰）
```

規則式分析在目前測試集（16 份條款、56 個欄位）的結果：56 個全部正確。後加的 5 份條款是在修改規則之前寫好並標註的，舊規則在這 16 份上是 51 對、5 錯（91%），錯在「取消演出／停辦課程」沒有被認出是例外情況、「伺服器位於日本」這類直接寫國家的說法沒有被認出是跨境傳輸，以及「病歷」不在資料字詞表裡；另外分類器不認得「退費」，把補習班退費辦法誤判成會員條款。這些都已修正。

**請注意**：這個測試集很小，而且有一部分是和規則一起寫的，準確率會偏高。要知道真實準確率，應該收集 30 到 50 份真實網站的條款，由組員各自標註後再評估。`tests/goldset/goldset.json` 的格式可以直接擴充。

## 專案結構

```
backend/
  app/
    main.py           API、管理後台 API、頁面路由
    pipeline.py       分析主流程（DFD 2.0）
    text_utils.py     正規化、雜湊、引文定位、HTML 轉文字
    classifier.py     文件分類
    verifier.py       引文與數字驗證、共識
    analyzers/        規則式分析、AI 分析
    models.py         資料表（對應 ERD）
    seed.py           文件類型、檢查欄位、企業集團的初始資料
    static/           首頁、網頁版、管理後台
    demo/             示範網站與虛構條款
  tests/              自動測試與人工標註測試集
  scripts/evaluate.py 準確率評估
backend-java/         Java（Spring Boot）版後端，功能與 backend/ 相同
extension/
  manifest.json       Chrome 擴充功能設定（Manifest V3）
  content.js          偵測勾選框、顯示卡片、送出時記錄同意
  card.js             十秒卡片（擴充功能與網頁版共用）
  background.js       讀取條款、呼叫 API、同意紀錄、每日改版檢查
  popup.*             我的同意紀錄、手動補記、設定
docs/architecture.md  與 DFD、ERD 的對應
```

## 已知限制

- PDF 格式的條款、需要登入才看得到的條款，目前不支援，卡片會請使用者直接閱讀原文。
- 條款放在彈出視窗時，支援以 `href="#id"`、`aria-controls`、`data-target` 指向頁面元素，或 `onclick="window.open(...)"` 開新視窗的寫法；其他寫法會改用連結文字（例如「服務使用條款」）在頁面上找開頭寫著同樣名稱的區塊。要點開才從伺服器載入的條款讀不到。
- 沒有勾選框、只有「我同意」按鈕的條款對話框（條款直接顯示在頁面上）：偵測到時會自動顯示卡片，按下按鈕即記錄同意。
- 「○我同意 ○我不同意」的選項按鈕：選「我同意」時顯示卡片。
- 「送出」偵測依賴表單的 submit 事件或常見的按鈕文字；用其他方式送出的網站，紀錄會標為「未確認」或沒有記錄，使用者可以手動補記。
- 規則式分析只涵蓋常見寫法，真實網站的準確率需要用更大的測試集評估。
- 管理後台使用單一權杖，只適合展示；正式上線需要帳號與權限管理。
