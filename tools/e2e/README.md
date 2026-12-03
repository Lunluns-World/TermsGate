# 端對端測試

用 mineflayer 機器人實際連上 Velocity，測試 limbo 流程。

## 環境

- Velocity 4.3.1（**僅限本機離線測試用** `online-mode = false`，`bind = 127.0.0.1:25599`；正式環境務必使用 `online-mode = true`），裝 TermsGate 與 velocity-limbo-handler 2.0.0
- 兩台 PicoLimbo：`limbo`（歡迎訊息 `LIMBO-SERVER`）、`lobby`（歡迎訊息 `LOBBY-SERVER`），`try = ["lobby"]`
- MariaDB（例如 `docker run ... mariadb:11`），TermsGate `config.yml` 指向它
- 條款資料可以直接寫入 `plugins/termsgate/terms-cache.json`（GitHub 讀不到時會使用快取）

## 用法

```bash
npm install
node bot.js <玩家名稱> '<步驟 JSON>'
```

步驟：

| 步驟 | 說明 |
|---|---|
| `["wait", "正規表示式", 秒]` | 等待聊天訊息 |
| `["absent", "正規表示式", 秒]` | 等待幾秒，確認沒有出現該訊息 |
| `["say", "/指令"]` | 送出指令（Velocity 有指令頻率限制，連續指令之間請加 `sleep`） |
| `["sleep", 秒]` | 等待 |
| `["kicked", "正規表示式", 秒]` | 等待被踢出 |

範例（新玩家在 limbo 同意後被送往 lobby）：

```bash
node bot.js NewPlayer '[["wait","LIMBO-SERVER"],["wait","/terms decline"],["sleep",2],["say","/terms accept"],["wait","已同意所有必要條款"],["wait","LOBBY-SERVER",20]]'
```
