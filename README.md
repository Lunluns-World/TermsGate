<p align="center">
  <img src="assets/logo.svg" alt="TermsGate Logo" width="128" height="128" />
</p>

<h1 align="center">TermsGate</h1>

<p align="center">
  適用於 <strong>Velocity 4.3.1+</strong> 的服務條款管理插件：從 GitHub Release 讀取版本化條款與修改紀錄、將玩家同意證據寫入 MariaDB，並支援 <strong>Limbo 隔離流程</strong>或<strong>無 Limbo 遊戲內提醒模式</strong>。
</p>

---

## 功能特色

- **GitHub Release 驅動的條款版本控制**
  - 自動讀取指定 GitHub 倉庫最新 Release 的 tag，從對應 tag 讀取各份條款 JSON（不讀 `main` / `dev` 分支），並自動快取至本機 `terms-cache.json`。
  - 支援解析 Release body 的修改紀錄，並於超過上限時附上「查看完整修改紀錄」連結。
  - 支援自訂 GitHub 網頁／API／Raw 基底網址、條款路徑樣板、逾時、回應大小上限與選填 Personal Access Token（跨網域重導向自動移除授權標頭）。
  - 開服首次成功取得、偵測到新版本、手動 `/terms reload` 或發生錯誤時才於後台記錄，定時檢查無變更時不洗版。
- **支援 Limbo 隔離與無 Limbo 模式**
  - **Limbo 模式（預設）**：未同意必要條款的玩家在登入或切換分流時會被導向 `limbo_server`（如 PicoLimbo），同意後自動返回原分流；完整整合 `velocity-limbo-handler` 2.0 Developer API（hold／retarget／release）。
  - **無 Limbo 模式**：可設定 `limbo_enabled: false`（或 `limbo_server: ""`），不需架設 limbo 伺服器，玩家照常進入分流並在遊戲內收到條款提示與定時提醒。
- **多元同意方式**
  - 點擊按鈕填入指令 `/terms accept <document> <token>` 或 `/terms acknowledge <document> <token>`（使用 `suggestCommand`，由玩家按 Enter 確認，並以提示識別碼防止點到舊提示），亦支援 `/terms accept` 一次同意全部顯示中條款（便於機器人帳號）。
  - 支援**聊天欄直接輸入同意所有條款**（`chat_accept`），提供四種模式：
    - `fixed`：輸入固定文字（例如「我同意」）
    - `any`：輸入任意非空白聊天文字
    - `random`：為每位玩家以 `SecureRandom` 產生隨機驗證碼（同份提示重發時自動保留，不中斷玩家輸入）
    - `list`：從候選清單中隨機抽出一組文字給玩家輸入
  - 提示訊息、Title 副標題、ActionBar 與 BossBar 均會動態提示玩家可輸入的驗證文字。
- **醒目提醒（支援 PicoLimbo 與一般分流）**
  - 全部由 Velocity 代理端原生發送，不依賴後端插件：螢幕中央 **Title／Subtitle**、畫面上方 **BossBar**（limbo 中附帶逾時倒數進度條）、快捷欄上方 **ActionBar**（limbo 中每 2 秒刷新保持顯示）與 **提示音效**（1.19.3+），皆可獨立開關與調整。
- **多語系翻譯與設定檔自動遷移**
  - 內建 `zh_TW`（繁體中文）、`en_US`（英文）、`zh_CN`（簡體中文），並支援於 `messages/<語言>.yml` 自訂任意語系。
  - 升級插件版本時自動偵測 `config_version`／`messages_version` 與舊版根目錄 `messages.yml`，先備份為 `*.v<舊版>.bak`，保留既有自訂值並補齊新鍵後原子寫回。
- **隱私與穩定性**
  - 資料庫僅記錄 UUID、同意當下玩家名稱、條款代號、版本、時間與同意方式，**不儲存 IP 或其他個資**。
  - 紀錄採只新增不覆蓋設計（同一玩家、條款、版本保留最早一筆作為同意證據）。
  - 所有網路與資料庫操作皆為非同步，不阻塞 Velocity 事件執行緒。

---

## 系統需求與安裝

- **Proxy**：Velocity `4.3.1` 以上（正式環境需使用可信玩家 UUID，例如 `online-mode = true`）
- **Java**：Java `25` 以上
- **資料庫**：MariaDB（建議 10.6+ / 11+；遠端資料庫建議啟用 TLS 並設定 `database.ssl_mode: "verify-full"`）
- **選填**：
  - Limbo 伺服器（例如 PicoLimbo），若不使用可將 `limbo_enabled` 設為 `false`
  - `velocity-limbo-handler` `2.0.0` 以上（共用同一台 limbo 時自動串接 API，無安裝時由 TermsGate 自行轉送）

### 安裝步驟

1. 從 Releases 下載或自行建置 shaded 成品 **`TermsGate-<version>.jar`**（**請勿**安裝不含依賴的 `TermsGate-<version>-plain.jar`），放入 Velocity 的 `plugins/` 資料夾。
2. 啟動 Velocity 產生預設 `plugins/termsgate/config.yml` 與 `plugins/termsgate/messages/zh_TW.yml`。
3. 編輯 `config.yml` 填入資料庫連線資訊、GitHub 條款倉庫、語言與需要的互動設定。
4. 執行 `/terms reload`（或重啟 Velocity）套用設定。

> **注意**：更新插件 `.jar` 檔案時請完整重啟 Velocity，勿使用 PlugMan 等熱重載工具；若僅修改設定檔、語言檔或欲立即同步 GitHub 條款，直接執行 `/terms reload` 即可。  
> 若有搭配 `ReconnectVelocity` 等記錄上次分流的插件，建議將 `limbo` 加入該插件的黑名單（`blacklist`）。

---

## 指令與權限

| 指令 | 權限 | 說明 |
|---|---|---|
| `/terms`（及設定的別名如 `/rules`） | 無 | 顯示各必要條款目前最新已公告版本與 `[查看條款]` 連結 |
| `/terms accept [document] [token]` | 無 | 同意暫存提示中的指定條款（按鈕會自動附上提示識別碼以防點到舊提示）；不帶名稱時同意目前顯示的所有條款 |
| `/terms acknowledge <document> [token]` | 無 | 一般更新（不需強制同意）的「知道了」（按鈕會自動附上提示識別碼） |
| `/terms decline` | 無 | 在 limbo 中：拒絕條款並踢出；在遊戲中：提示下次登入或切換分流仍需同意 |
| `/terms status <玩家\|UUID>` | `termsgate.admin` | 查詢玩家各條款同意紀錄與目前狀態（支援線上名稱、離線紀錄名稱、UUID 與主控台） |
| `/terms reload` | `termsgate.admin` | 重新讀取設定檔、語系檔、指令別名、資料庫設定並立即同步 GitHub 條款 |

---

## 設定檔說明（`config.yml`）

首次啟動會自動建立於 `plugins/termsgate/config.yml`，缺少的鍵會以預設值補齊；升級版本時會自動備份原檔（`config.yml.v<舊版>.bak`）並遷移。

```yaml
config_version: 2

# 語言設定（內建：zh_TW、en_US、zh_CN；對應 plugins/termsgate/messages/<language>.yml）
language: "zh_TW"

# 所有日期判斷與 /terms status 時間顯示的 IANA 時區
timezone: "Asia/Taipei"

# 條款 GitHub 倉庫（owner/name）
github_repo: "Lunluns-World/Rules-Terms"

# GitHub 進階設定（全數要求 https:// 基底網址）
github:
  web_base_url: "https://github.com"
  api_base_url: "https://api.github.com"
  raw_base_url: "https://raw.githubusercontent.com"
  terms_path_template: "terms/{document}.json"
  token: ""                      # 選填：GitHub Token（提高 API 額度或讀取私有倉庫）
  send_token_to_raw: false       # 自訂非官方且異主機 raw_base_url 時是否傳送 token（預設 false）
  connect_timeout_seconds: 10    # 1–60
  request_timeout_seconds: 15    # 1–120
  max_response_bytes: 1048576    # 16384–10485760（預設 1 MiB）

# 必要條款清單（對應 terms_path_template 的 {document}）
required_documents: ["general", "minecraft"]

# Limbo 設定（設為 false 或將 limbo_server 留空即為無 limbo 模式）
limbo_enabled: true
limbo_server: "limbo"
limbo_prompt_repeat_seconds: 60  # 5–3600
limbo_timeout_minutes: 10
limbo_ping_timeout_seconds: 3    # 1–30
limbo_ping_cache_seconds: 10     # 0–300

# 定期檢查與遊戲內提醒
check_interval_minutes: 30
reminder_interval_minutes: 30
fail_open: true                  # 無法取得條款或資料庫時：true 放行 / false 拒絕
changelog_max_lines: 3           # 0–20；0 代表不顯示修改紀錄
command_aliases: ["rules"]       # /terms 以外的別名，留空 [] 表示無別名

# 聊天欄輸入文字同意所有條款
chat_accept:
  mode: "disabled"               # disabled / fixed / any / random / list
  only_in_limbo: true            # 無 limbo 模式下會自動在一般分流生效
  ignore_case: true
  fixed_text: "我同意"
  random_length: 6               # 2–32
  random_charset: "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
  phrases:
    - "我已閱讀並同意條款"
    - "同意服務條款"
    - "我接受伺服器規範"

# 醒目提醒（Velocity 代理端直接發送，PicoLimbo 與一般分流皆有效）
notifications:
  title:
    enabled: true
    fade_in_ms: 300
    stay_ms: 6000
    fade_out_ms: 1000
  action_bar:
    enabled: true
  boss_bar:
    enabled: true
    color: "YELLOW"              # PINK / BLUE / RED / GREEN / YELLOW / PURPLE / WHITE
    overlay: "PROGRESS"          # PROGRESS / NOTCHED_6 / NOTCHED_10 / NOTCHED_12 / NOTCHED_20
  sound:
    enabled: true
    name: "minecraft:block.note_block.pling"
    volume: 1.0                  # 0.0–2.0
    pitch: 1.2                   # 0.5–2.0

database:
  host: "localhost"
  port: 3306
  name: "termsgate"
  user: "termsgate"
  password: ""
  table: "terms_acceptance"      # 只允許英數與底線且不可由數字開頭
  pool_size: 4                   # 1–32
  connection_timeout_ms: 5000    # 500–60000
  socket_timeout_ms: 10000       # 1000–120000
  ssl_mode: "disable"            # disable（本機預設）/ trust / verify-ca / verify-full（遠端建議）
```

> **關於 Minecraft 1.19.1+ 聊天同意**：由於 Velocity 針對 1.19.1+ 簽章聊天若取消封包會導致客戶端斷線，TermsGate 的 `chat_accept` 僅監聽最終未被其他插件攔截的聊天內容以觸發同意，不阻斷聊天封包（在 PicoLimbo 中聊天本就不會廣播給他人）。  
> **關於私有倉庫與自訂鏡像**：設定 `github.token` 可提高 API 額度或讓代理端讀取私有倉庫 JSON；但 `[查看條款]` 與 `[查看完整修改紀錄]` 會開啟玩家瀏覽器的 `web_base_url` 頁面，若倉庫為私有且玩家無存取權限，請將公開可讀的條款網站填於 `web_base_url` 或改用公開條款倉庫。官方 `raw.githubusercontent.com` 或與 `api_base_url` 同來源的 `raw_base_url` 會自動沿用 Token；若使用自訂非官方且異來源的 `raw_base_url` 且需要攜帶 Token，必須明確將 `github.send_token_to_raw` 設為 `true`（請確認該鏡像完全受信任）。HTTP 重導向僅允許同來源、設定的 API／Raw 來源或官方 GitHub HTTPS 主機。

### 多語系翻譯與自訂語言

1. 內建支援 `zh_TW`、`en_US`、`zh_CN`，修改 `config.yml` 的 `language` 後執行 `/terms reload` 即可切換並自動產生 `plugins/termsgate/messages/<language>.yml`。
2. 若要新增自訂語言（例如 `ja_JP`），將 `messages/en_US.yml` 複製為 `plugins/termsgate/messages/ja_JP.yml` 翻譯後，將 `language` 設為 `"ja_JP"` 並 `/terms reload`；未翻譯的鍵會自動以預設語系補齊。
3. 從舊版（根目錄 `messages.yml`）升級時，當 `language` 為 `zh_TW` 且 `messages/zh_TW.yml` 尚未建立時，會自動將舊版自訂內容合併遷移至 `messages/zh_TW.yml`，並把原檔備份為 `messages.yml.v<舊版>.bak`（不覆寫既有備份）。遷移 `config.yml` 時會保留原本的 POSIX 檔案權限（新建時預設限制為僅擁有者可讀寫 `0600`）。

---

## 資料庫結構

插件啟動並連上 MariaDB 後會自動建立資料表（名稱依 `database.table`，預設為 `terms_acceptance`）：

```sql
CREATE TABLE IF NOT EXISTS `terms_acceptance` (
  uuid        CHAR(36)    NOT NULL,
  name        VARCHAR(16) NOT NULL,  -- 同意當下的玩家名稱
  document    VARCHAR(32) NOT NULL,
  version     VARCHAR(16) NOT NULL,
  accepted_at BIGINT      NOT NULL,  -- Unix 毫秒，查詢時依設定時區格式化
  method      VARCHAR(16) NOT NULL,  -- limbo / in_game / acknowledged
  PRIMARY KEY (uuid, document, version),
  INDEX idx_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

---

## 項目目錄結構說明

```text
TermsGate/
├── .github/workflows/modrinth-sync.yml       # GitHub Release／MODRINTH.md／圖示自動同步至 Modrinth
├── assets/
│   ├── logo.svg                              # 專案純向量幾何 Logo（Gate-Page）
│   └── logo.png                              # Modrinth 512×512 PNG 圖示
├── build.gradle.kts                          # Gradle 建置與 ShadowJar（relocate HikariCP、MariaDB Connector/J）
├── settings.gradle.kts                       # Gradle 專案名稱設定
├── LICENSE                                   # MIT 授權條款
├── CLAUDE.md                                 # 專案規格與開發約定
├── MODRINTH.md                               # Modrinth 英文專案介紹頁（自動同步來源）
├── README.md                                 # 專案完整說明文件（繁體中文）
├── src/
│   ├── main/
│   │   ├── java/tw527e/termsgate/
│   │   │   ├── TermsGatePlugin.java          # Velocity 插件進入點、生命週期管理與反註冊清理
│   │   │   ├── TermsUpdater.java             # 依 check_interval_minutes 定時同步 GitHub 條款
│   │   │   ├── command/                      # 指令與查詢呈現
│   │   │   │   ├── TermsCommand.java         # /terms（與自訂別名）指令樹與 /terms reload
│   │   │   │   ├── TermsOverview.java        # /terms 條款總覽訊息組裝
│   │   │   │   ├── StatusCommand.java        # /terms status <玩家|UUID> 非同步查詢
│   │   │   │   └── StatusRenderer.java       # 同意紀錄報表渲染（套用設定時區）
│   │   │   ├── config/                       # 設定檔、語系檔、驗證與自動遷移
│   │   │   │   ├── ConfigManager.java        # 執行緒安全的設定與語系管理（失敗沿用舊值）
│   │   │   │   ├── ConfigParser.java         # config.yml 嚴格驗證與預設值解析
│   │   │   │   ├── YamlFiles.java            # YAML 讀取、版本自動遷移、備份與原子寫入
│   │   │   │   ├── Messages.java             # MiniMessage 訊息載入與 <prefix> 解析
│   │   │   │   ├── PluginConfig.java         # 不可變主設定模型
│   │   │   │   ├── GitHubConfig.java         # GitHub URL、路徑樣板、逾時、Token 設定
│   │   │   │   ├── ChatAcceptConfig.java     # 聊天同意模式與候選字設定
│   │   │   │   ├── NotificationConfig.java   # Title／ActionBar／BossBar／Sound 設定
│   │   │   │   ├── DatabaseConfig.java       # MariaDB 連線、資料表與連線池設定
│   │   │   │   └── ConfigException.java      # 設定檔錯誤例外（一次回報所有問題）
│   │   │   ├── gate/                         # 核心條款閘道、Limbo 與醒目提醒流程
│   │   │   │   ├── GateService.java          # 登入／切服／聊天同意／無 limbo／提醒與放行流程
│   │   │   │   ├── GateListener.java         # Velocity 事件監聽器轉發
│   │   │   │   ├── GateEvaluator.java        # 純邏輯：計算玩家狀態（ALLOW / REQUIRE_ACCEPT / UNVERIFIABLE）
│   │   │   │   ├── Evaluation.java           # 單次判斷結果集合
│   │   │   │   ├── DocumentState.java        # 單份條款的狀態、最新版本與是否需明確同意
│   │   │   │   ├── Prompt.java               # 暫存提示（顯示版本與聊天挑戰）
│   │   │   │   ├── PromptCheck.java          # accept / acknowledge 暫存比對（防過期條款誤同意）
│   │   │   │   ├── PromptRenderer.java       # 條款提示、修改紀錄與按鈕訊息組裝
│   │   │   │   ├── ChatChallenge.java        # 聊天同意驗證（fixed / any / random / list）
│   │   │   │   ├── LimboSession.java         # 玩家 limbo 階段狀態、排程與倒數進度
│   │   │   │   ├── LimboBridge.java          # VLH 協調介面（未安裝時使用 NONE）
│   │   │   │   ├── VlhBridge.java            # VLH 2.0 Developer API 實作（防重複 hold 與全數釋放）
│   │   │   │   ├── VlhBridgeFactory.java     # 安全偵測與建立 VlhBridge
│   │   │   │   └── StatusReport.java         # /terms status 查詢資料模型
│   │   │   ├── github/
│   │   │   │   └── GitHubClient.java         # GitHub API／Raw 非同步讀取（串流上限與安全重導向）
│   │   │   ├── storage/                      # MariaDB 持久化層
│   │   │   │   ├── Storage.java              # 動態切換連線池管理
│   │   │   │   ├── AcceptanceStore.java      # 同意紀錄儲存介面
│   │   │   │   ├── MariaDbAcceptanceStore.java # HikariCP + MariaDB 非同步實作
│   │   │   │   ├── AcceptanceRecord.java     # 同意紀錄模型
│   │   │   │   ├── AcceptanceMethod.java     # limbo / in_game / acknowledged 列舉
│   │   │   │   └── StorageException.java     # 資料庫例外
│   │   │   └── terms/                        # 條款解析、版本計算、修改紀錄與快取
│   │   │       ├── TermsRepository.java      # 條款快照管理、錯誤沿用與靜默定時更新
│   │   │       ├── TermsCache.java           # 本機 terms-cache.json 原子讀寫與驗證
│   │   │       ├── TermsParser.java          # terms/<document>.json 嚴格驗證解析
│   │   │       ├── VersionEvaluator.java     # 最低必要版本、最新已公告版本與同意狀態計算
│   │   │       ├── Changelog.java            # Release body <!-- document --> 修改紀錄解析
│   │   │       ├── TermsDates.java           # 時區日期輔助
│   │   │       ├── TermsSource.java          # 條款資料來源介面
│   │   │       ├── TermsSnapshot.java        # 條款與最新 Release 快照
│   │   │       ├── LoadedDocument.java       # 帶來源 tag 的單份條款
│   │   │       ├── TermsDocument.java        # 條款文件模型
│   │   │       ├── TermsVersion.java         # 單一版本中繼資料模型
│   │   │       ├── TermsStatus.java          # REQUIRED / NOTICE / UP_TO_DATE
│   │   │       ├── ReleaseInfo.java          # Release tag、body、html_url
│   │   │       ├── RefreshResult.java        # 讀取結果摘要
│   │   │       ├── TermsFetchException.java  # 網路抓取例外
│   │   │       └── TermsParseException.java  # JSON 解析例外
│   │   └── resources/
│   │       ├── config.yml                    # 預設主設定檔
│   │       └── messages/                     # 內建多語系訊息檔
│   │           ├── zh_TW.yml                 # 繁體中文（預設）
│   │           ├── en_US.yml                 # 英文
│   │           └── zh_CN.yml                 # 簡體中文
│   └── test/java/tw527e/termsgate/           # JUnit 6 單元與 MariaDB 整合測試
└── tools/e2e/                                # Mineflayer 端對端測試機器人與說明
```

---

## 對接的 Terms 倉庫目錄結構說明

TermsGate 會對接一個存放服務條款的 GitHub 倉庫（例如 `Lunluns-World/Rules-Terms`），並固定透過 **GitHub Release（`/releases/latest`）的 tag** 讀取檔案，絕不直接讀取 `main` 或 `dev` 分支，確保條款版本與全文連結可追溯。

### 建議倉庫目錄結構

```text
Rules-Terms/
├── General.md                  # 條款全文（對應 general.json 中的 "file" 欄位）
├── Minecraft.md                # 條款全文（對應 minecraft.json 中的 "file" 欄位）
├── terms/                      # 對應 config.yml 的 github.terms_path_template（預設 terms/{document}.json）
│   ├── general.json            # 條款代號 "general" 的版本定義
│   └── minecraft.json          # 條款代號 "minecraft" 的版本定義
└── .github/
    └── workflows/              # （選填）自動產生 Release 與修改紀錄的 GitHub Actions
```

> 條款全文 `.md` 檔可放在倉庫根目錄或子目錄（例如 `docs/Minecraft.md`），只要在對應 JSON 的 `file` 欄位填寫安全的相對路徑即可（不可為 `/` 開頭或包含 `..`）。

### 條款中繼資料格式（`terms/<document>.json`）

每份列在 `required_documents` 的條款都需要一個對應的 JSON 檔（例如 `terms/minecraft.json`）：

```json
{
  "document": "minecraft",
  "title": "Minecraft 服務條款",
  "file": "Minecraft.md",
  "versions": [
    {
      "version": "2026.12.01",
      "published_at": "2026-11-24",
      "effective_at": "2026-12-01",
      "require_accept": true,
      "summary": "首次發布"
    },
    {
      "version": "2026.12.15",
      "published_at": "2026-12-15",
      "effective_at": "2026-12-22",
      "require_accept": true,
      "summary": "新增公共建築規範"
    }
  ]
}
```

#### 欄位與驗證規則

| 欄位 | 型別 | 驗證規則與說明 |
|---|---|---|
| `document` | string | 必須與檔名／`required_documents` 中的條款代號完全一致（`[a-z0-9_-]{1,32}`） |
| `title` | string | 顯示給玩家的條款名稱，不可空白 |
| `file` | string | 條款全文相對路徑（`[A-Za-z0-9._-/]{1,200}`，不可含 `..` 或以 `/` 開頭），用於產生 `{web_base_url}/{repo}/blob/{tag}/{file}` |
| `versions` | array | 版本清單（不可有重複的 `version`） |
| `versions[].version` | string | 固定 `YYYY.MM.DD` 有效日期格式（補零，可直接字串比大小） |
| `versions[].published_at` | string | 公告日期 `YYYY-MM-DD`（依設定 `timezone` 判斷） |
| `versions[].effective_at` | string | 生效日期 `YYYY-MM-DD`，不可早於 `published_at` |
| `versions[].require_accept` | boolean | `true` 表示到期後強制重新同意；`false` 表示一般更新通知（按「知道了」即可） |
| `versions[].summary` | string | 簡短變更摘要（純文字顯示，不解析 MiniMessage，最長 1000 字元） |
| `versions[].file` | string（選填） | 覆寫該版本的條款全文相對路徑（規則同頂層 `file`）。當同一 Release 中預告尚未到達 `published_at` 的未來大改版時，建議替各版本指定獨立檔案路徑，避免玩家看到新全文卻記錄舊版本號 |

#### 版本發布與證據完整性建議

- **使用不可變 Release／Tag**：請勿在發布後重寫或移動已發布的 GitHub Release tag（建議在倉庫啟用 GitHub Immutable Releases），確保 `blob/{tag}/{file}` 事後可核對。
- **保留歷史版本與遞增版號**：歷史有效版本應保留在 `versions` 陣列中，切勿在已公告較高版本號之後，再插入比該版本更小的強制版本。
- **切換條款倉庫時區分識別**：若將 `github_repo` 換成完全不同的條款倉庫，請同時更換 `database.table` 或使用新的 `document` 代號，避免與原倉庫的同名同版同意紀錄混用。

#### 版本判斷規則

- **最低必要版本**：`require_accept == true` 且 `effective_at <= 今天` 的最大版本。
- **最新已公告版本**：`published_at <= 今天` 的最大版本。
- **無任何同意紀錄的新玩家**：只要有任何已公告版本就視為「必須同意」（不等生效日）。
- **已有紀錄的老玩家**：
  - 玩家版本 `< 最低必要版本` → **必須同意**（送往 limbo，或於無 limbo 模式在遊戲內提示）。
  - 否則若玩家版本 `< 最新已公告版本` → **顯示通知**（登入時提示；若中間跨過任一 `require_accept == true` 的已公告版本顯示 `[同意]`，否則顯示 `[知道了]`）。
  - 同意後一律記錄當下顯示的**最新已公告版本**。

### GitHub Release 與修改紀錄（Release body）格式

建立 Release 時：
1. **Tag 名稱**只允許 `[A-Za-z0-9._+-/]{1,100}`（不可含 `..` 或以 `/` 開頭／結尾），例如 `v2026.12.15` 或 `2026.12.15`。
2. **Release body** 若要於遊戲內顯示修改紀錄，請依條款代號使用 `<!-- <document> -->` 標記分段：

```markdown
## 全平台通用服務條款
<!-- general -->
- 調整帳號使用定義 (1234abc)

## Minecraft 服務條款
<!-- minecraft -->
- 新增公共建築規範 (a1b2c3d)
- 修正第 3 條錯字 (e4f5a6b)
- 補充紅石機關限制 (0123456)
```

解析規則：
- 從 `<!-- <document> -->` 下一行讀到下一個 `## ` 標題或結尾。
- 僅計算 `- ` 或 `* ` 開頭的清單項目，自動移除行尾 ` ([0-9a-f]{7,40})` commit 雜湊，並當純文字渲染（避免 MiniMessage 注入）。
- 最多顯示 `changelog_max_lines` 項，超過時顯示「…還有 N 項」與 `[查看完整修改紀錄]`（僅當 `html_url` 屬於 `{web_base_url}/{repo}/releases/` 時顯示按鈕）。
- 僅在「該份條款來自最新 Release 的 tag」且「顯示的版本是該 JSON 中最新版本」時顯示修改紀錄。

---

## 建置與測試

```bash
# 執行所有單元測試
./gradlew test

# 建置單一 shaded jar（輸出於 build/libs/TermsGate-<version>.jar；另會產生 -plain.jar，部署時請選 shaded 版）
./gradlew assemble

# 執行包含 MariaDB 的整合測試（選填；測試會連線至專用資料庫 termsgate_test 並刪除／重建測試資料表，請勿指向正式資料庫）
TERMSGATE_TEST_DB="127.0.0.1:3306" ./gradlew test
```

端對端測試（使用 Mineflayer 機器人連上實際 Velocity 實例）請參考 [tools/e2e/README.md](tools/e2e/README.md)。
