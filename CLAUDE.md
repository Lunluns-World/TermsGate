# TermsGate

Lunlun's World 的 Velocity 插件：讀取 GitHub 上的條款版本，記錄玩家同意紀錄，未同意者送往 limbo 伺服器同意後才放行。

> 專案名稱 TermsGate 為暫定，可自行更改。

## 技術規格

- 平台：Velocity 4.3.1 插件（不是 Paper 插件）
- 語言：Java 25（Velocity 4.3.1 API 以 Java 25 編譯）
- 套件名稱：`tw527e.termsgate`
- 建置：Gradle（Kotlin DSL），輸出單一 shaded jar
- 資料庫：MariaDB（MariaDB Connector/J），連線池用 HikariCP（兩者都需 relocate）
- JSON：Gson（Velocity 內建，不需 shade）
- YAML：Configurate YAML（Velocity 內建，不需 shade）
- 訊息格式：Adventure / MiniMessage，所有玩家看到的文字放在 `messages/<language>.yml`（內建 `zh_TW`、`en_US`、`zh_CN`，預設為繁體中文），升級時自動備份並遷移設定與語系檔
- 時區：預設 `Asia/Taipei`，可在 `config.yml` 的 `timezone` 欄位設定 IANA 時區名稱
- Limbo 模式：預設啟用 `limbo_enabled: true`；亦可設為 `false`（或將 `limbo_server` 留空）以無 limbo 模式運作

## 條款資料來源

- 倉庫：`Lunluns-World/Rules-Terms`（公開）
- 最新發布版本：`GET https://api.github.com/repos/{repo}/releases/latest`，取 `tag_name`
- 條款資料：`https://raw.githubusercontent.com/{repo}/{tag}/terms/{document}.json`
  - 一律讀取 **tag** 底下的檔案，不可讀 `main` 或 `dev`
- 每份條款一個 json，格式：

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
    }
  ]
}
```

- 版本號固定 `YYYY.MM.DD`（補零），可直接用字串比較大小
- 條款全文連結：`https://github.com/{repo}/blob/{tag}/{file}`
- 讀取頻率：每 `check_interval_minutes` 分鐘一次；另提供 `/terms reload`
- 讀取成功後寫入本機快取（plugin data folder）；GitHub 無法連線時使用快取
- GitHub API 未驗證限制為每小時 60 次，請求要帶 `User-Agent`

## 版本判斷邏輯

對 `required_documents` 中的每一份條款：

- **最低必要版本** = `require_accept == true` 且 `effective_at <= 今天` 的版本中，最大者
- **最新已公告版本** = `published_at <= 今天` 的版本中，最大者
- 玩家的版本 = 資料庫中該玩家、該條款最大的 `version`

判斷結果（「沒有紀錄」時，只要有任何已公告版本就必須同意，**不等生效日**；例如 11/24 公告、12/01 生效，11/24 起沒有紀錄的玩家就會被送進 limbo）：

| 狀態 | 條件 | 處理 |
|---|---|---|
| 必須同意 | 玩家沒有紀錄，或玩家版本 < 最低必要版本 | 進入 limbo 流程 |
| 顯示通知 | 玩家版本 < 最新已公告版本，但不需強制 | 登入時顯示提示，不強制 |
| 正常 | 其他 | 不處理 |

同意時記錄的是 **最新已公告版本**（新版包含舊版規定，同意新版即涵蓋舊版）。

## 玩家流程

### 登入與切換分流
- 實作：登入的第一次連線也會觸發 `ServerPreConnectEvent`，因此登入與切換分流都在 `ServerPreConnectEvent`（最後順序）統一判斷
- 任一必要條款為「必須同意」→ 改送 `limbo_server`，並記住原本要去的伺服器
- 在 limbo 中顯示條款提示；玩家 `/terms accept` 後，送往原本要去的伺服器
- `/terms decline` → 踢出，顯示「需同意條款才能遊玩」
- 在 limbo 中每 `limbo_prompt_repeat_seconds` 秒（預設 60 秒）重新顯示一次提示
- 停留 limbo 超過 `limbo_timeout_minutes` 未回應 → 踢出（從進入 limbo 起算，只同意部分條款不會重新計時）
- limbo 當機或連不上時放行：放開 VLH 的 hold，若 VLH 因佇列把玩家改送回 limbo，改回原本的目的地
- 下次登入重新顯示

### 正在遊玩時新版本生效
- **不強制傳送**
- 每 `reminder_interval_minutes` 分鐘在聊天欄提醒一次
- 玩家在遊戲中同意即記錄，下次登入或切換分流不再送 limbo
- 未同意者，下次登入或切換分流時才送 limbo

### 一般更新（不需同意）
- 登入時顯示提示（含變更摘要與連結），附「知道了」按鈕，直到玩家處理為止
- 按「知道了」後寫入資料庫，`method` 為 `acknowledged`，之後不再顯示

## 條款提示訊息

範例（在 limbo 中）：

```
[Lunlun's World] 服務條款已更新，請同意後再進入伺服器
Minecraft 服務條款已更新（2026.12.15），12/22 起生效
摘要：新增公共建築規範
- 新增公共建築規範
- 修正第 3 條錯字
…還有 3 項 [查看完整修改紀錄]
[查看條款] [同意]
全平台通用服務條款已更新（2026.12.01），12/01 起生效
摘要：首次發布
[查看條款] [同意]
點 [同意] 後按 Enter 送出；不同意請輸入 /terms decline。
```

- 最上面是總標題（limbo 中必須同意／遊玩中有新版本生效／一般更新，各用不同文字）；在 limbo 中最後加上 `/terms decline` 的說明
- 中間每份條款一個區塊：條款標題（版本、生效日）→ 摘要 → 修改紀錄（見「修改紀錄」）→ 按鈕；各條款分開同意
- `[查看條款]`：`ClickEvent.openUrl`，連到該版本 tag 的條款全文
- `[同意]`：**`ClickEvent.suggestCommand("/terms accept <document> <token>")`**，只填入聊天欄，玩家要自己按 Enter 送出（附帶提示識別碼防止點到舊提示）。**不可用 `runCommand`**
  - 滑鼠懸停顯示說明：「點擊後會填入指令，按下 Enter 即同意此版本的條款」
- 每一行放 `[同意]` 還是 `[知道了]`：
  - 玩家沒有紀錄，或在「玩家版本 < v ≤ 最新已公告版本」之間有任何 `require_accept == true` 的已公告版本 v（包含尚未生效的）→ `[同意]`
  - 否則（中間都是不需同意的更新）→ `[知道了]`（`/terms acknowledge <document>`）
  - 理由：同意新版即涵蓋舊版，所以不能用「知道了」跳過需要同意的版本
- `/terms accept`（不帶條款名稱，機器人使用）＝同意目前顯示的所有條款
- 顯示提示時，把「這次顯示給該玩家的各條款版本」存在記憶體（以 UUID 為 key）
- `/terms accept` 時：
  - 記錄的是上述暫存的版本，不是當下最新版本
  - 若暫存版本已不是最新（送出前剛好有新版本發布），不記錄，重新顯示最新提示
  - 沒有暫存提示時（例如玩家直接手打指令），先顯示提示，不直接記錄

## 修改紀錄（Release body）

- 讀取 `releases/latest` 時，一併取得 `body` 與 `html_url`，存入本機快取
- `body` 依條款分段，每段格式：

```
## Minecraft 服務條款
<!-- minecraft -->
- 新增公共建築規範 (a1b2c3d)
- 修正第 3 條錯字 (e4f5a6b)
```

- 以 `<!-- {document} -->` 標記找出 `required_documents` 對應的段落；標記下一行起到下一個 `## ` 或結尾為止
- 段落中只有 `- ` 或 `* ` 開頭的行算一項（子項目也算一項），空行與其他行忽略；Markdown 照原文顯示，不轉換
  - workflow 實際只會產生 `- 訊息 (編號)` 的單層清單，其他情況只是防呆
- 每項去掉行尾的 commit 編號後顯示：只去掉符合 `\s\([0-9a-f]{7,40}\)$`（空白＋半形括號內 7–40 個小寫 16 進位字元）的部分
- 最多顯示 `changelog_max_lines` 項（預設 3，範圍 0–20；超出範圍時套用邊界值並在後台警告；0 代表完全不顯示修改紀錄，也不顯示「…還有 N 項」與連結）
- 超過時顯示「…還有 N 項」與 `[查看完整修改紀錄]`（`openUrl` 到 `html_url`）
  - `html_url` 必須符合 `{web_base_url}/{repo}/releases/` 同來源與正規化路徑才顯示按鈕，否則只顯示「…還有 N 項」
- 某份條款在 body 中沒有對應段落（或段落中沒有任何項目）時，只顯示 `summary`，不顯示修改紀錄
- 只有「提示顯示的版本就是該 tag json 中最大的版本」且「該份條款資料來自最新 Release 的 tag」時才顯示修改紀錄，否則只顯示 `summary`
  - 例如尚未到 `published_at` 的版本已放進 Release，或該份 json 讀取失敗而沿用舊 tag 的資料
- body 一律當純文字插入訊息，不經 MiniMessage 解析
- `/terms` 總覽不顯示修改紀錄
- 只顯示最新一次 Release 的紀錄；玩家跳過多個版本時，不逐一讀取中間的 Release
- body 解析失敗不可影響同意流程，失敗時略過修改紀錄

提示訊息範例：

```
[Lunlun's World] Minecraft 服務條款已更新（2026.12.15），12/22 起生效
摘要：新增公共建築規範
- 新增公共建築規範
- 修正第 3 條錯字
…還有 3 項 [查看完整修改紀錄]
[查看條款] [同意]
```

`config.yml` 新增：

```yaml
changelog_max_lines: 3
```

## 資料庫

```sql
CREATE TABLE IF NOT EXISTS terms_acceptance (
  uuid        CHAR(36)    NOT NULL,
  name        VARCHAR(16) NOT NULL,  -- 同意當下的玩家名稱（伺服器為 online mode）
  document    VARCHAR(32) NOT NULL,
  version     VARCHAR(16) NOT NULL,
  accepted_at BIGINT      NOT NULL,  -- unix 毫秒，顯示時轉為 Asia/Taipei
  method      VARCHAR(16) NOT NULL,  -- limbo / in_game / acknowledged
  PRIMARY KEY (uuid, document, version),
  INDEX idx_name (name)
);
```

- 只新增，不覆蓋、不刪除舊紀錄（作為同意證據）；同一玩家、條款、版本重複同意時保留最早那筆
- `/terms status <玩家>`：線上玩家直接查；離線玩家以紀錄中的 `name` 查 UUID；也可以直接輸入 UUID。主控台可使用
- **不得儲存 IP 或其他個資**（玩家名稱除外，僅存於上表）
- 所有資料庫與網路操作必須非同步，不可阻塞 Velocity 事件執行緒；事件中需要等待結果時使用 `EventTask.async` 或 `EventTask.resumeWhenComplete`

## 設定檔（config.yml）

```yaml
github_repo: "Lunluns-World/Rules-Terms"
required_documents: ["general", "minecraft"]
limbo_server: "limbo"
check_interval_minutes: 30
reminder_interval_minutes: 30
limbo_timeout_minutes: 10
fail_open: true        # 讀不到資料時是否放行：true 照常遊玩，false 踢出並顯示「暫時無法驗證條款」
changelog_max_lines: 3 # 提示中每份條款最多顯示幾項修改紀錄（0–20，0 為不顯示）
database:
  host: "localhost"
  port: 3306
  name: "termsgate"
  user: "termsgate"
  password: ""
```

## 指令與權限

| 指令 | 權限 | 說明 |
|---|---|---|
| `/terms`、`/rules` | 無 | 顯示各條款目前版本與連結 |
| `/terms accept [document]` | 無 | 同意目前顯示的該份條款；不帶名稱時同意所有顯示中的條款 |
| `/terms acknowledge <document>` | 無 | 一般更新的「知道了」 |
| `/terms decline` | 無 | 在 limbo 中：不同意並踢出；在遊戲中：不踢人，提示下次登入或切換分流時需同意（暫存提示保留，之後仍可直接同意） |
| `/terms status <玩家>` | `termsgate.admin` | 查詢玩家各條款同意的版本與時間 |
| `/terms reload` | `termsgate.admin` | 立即重新讀取 GitHub 與設定檔 |

## 現有環境（必須相容）

- **limbo 伺服器使用 PicoLimbo**：不能安裝插件，所有邏輯（指令、訊息、逾時、轉送）都必須在 Velocity 端完成
- **Velocity 已安裝 velocity-limbo-handler 2.0.0**（VLH，`AkselGlyholt/velocity-limbo-handler`）：後端斷線時會把玩家暫存到 limbo，恢復後自動送回原伺服器
- 調查結論：
  - VLH 送人用 `createConnectionRequest().connect()`，會觸發 `ServerPreConnectEvent`，TermsGate 可攔截
  - VLH 會把**任何**進入它 limbo 的玩家排進佇列並每 3 秒嘗試送出，不協調的話會無限重試
- **採用方式：TermsGate 與 VLH 共用同一台 limbo**，透過 VLH 2.0 Developer API（`velocity-limbo-handler-api`，compileOnly、不 shade）協調：
  - `ServerPreConnectEvent` 將未同意的玩家改導向 `limbo_server`，並在 VLH 的 `PlayerEnteredLimboEvent`（以及進服重試機制）使用 `holdPlayer` 讓 VLH 不送走他
  - 同意後先 `retargetPlayer` 到原本要去的伺服器，再釋放 hold，由 VLH 負責送人與排隊
  - VLH 未載入、回報 NOT_READY 或 retarget 失敗時，釋放 hold 並由 TermsGate 自行轉送
- `ServerPreConnectEvent` 以最後順序再檢查一次（看 `getResult().getServer()`）：**未同意條款的玩家，不能經由任何路徑進入 `limbo_server` 以外的伺服器**
  - 唯一例外：`limbo_server` 不存在或無法連線時放行（優先度較高）

## 異常處理

- GitHub 無法連線：使用本機快取；連快取都沒有時，依 `fail_open` 決定放行或拒絕，並記錄警告
- 資料庫無法連線：依 `fail_open` 處理，並記錄警告
- 同意時資料庫寫入失敗：仍然放行，並提示玩家「因未成功寫入，下次可能需要再次同意」；多份條款都寫入失敗也一樣放行
- `required_documents` 中的條款在該 tag 下找不到 json：視為讀取失敗，沿用上一份有效資料；沒有上一份時依 `fail_open`
- `limbo_server` 不存在或無法連線：放行並記錄錯誤，不可讓玩家卡住
- json 格式錯誤：忽略該次讀取，沿用上一份有效資料（每份條款各自沿用，連結使用該份資料當時的 tag）
- 設定檔有誤：啟動時記錄錯誤並不啟用 TermsGate；`/terms reload` 時沿用原本的設定
- 機器人帳號同樣需要同意，由機器人程式自行送出 `/terms accept`

## 開發規範

- 使用者以繁體中文溝通，程式碼註解與 commit 訊息使用繁體中文
- Git commit 一律使用 `TW527E <github@tw527e.zip>`，不可在 commit 資訊中使用其他 email
- 核心判斷邏輯（版本計算、暫存比對）要和 Velocity API 分離，並撰寫單元測試
- 不得新增未在本文件列出的資料蒐集
