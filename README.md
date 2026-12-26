# tokaRewards

伺服器獎勵與活動插件，提供簽到、貨幣、物品與收藏稱號。使用 UUID 識別玩家；貨幣由 tokaEconomy 入帳，稱號由 tokaProfiles 保存，不授予管理權限。

`/reward` 顯示簡介與入口，`/reward menu` 開啟獎勵首頁，可查看簽到、活動、待領獎勵與稱號收藏；每日簽到停用不影響活動。玩家功能使用 `tokaRewards.use`，管理功能使用 `tokaRewards.admin`；管理視窗使用 `/reward admin`。

## 功能與狀態

| 功能 | 說明 |
| --- | --- |
| 每日簽到、自動簽到、連續天數 | 預設停用，由 daily.enabled 開啟 |
| 跨月、跨年換日 | 依 daily.timezone 計算，預設 Asia/Taipei |
| 投票查詢與金額加成 | 選用；須自行設定 API key。`vote.claim` 開啟時，加成發出後在投票網站標示為已領取 |
| 挖礦獎勵 | 在指定區域挖礦有機率得到貨幣，預設停用 |
| 贊助獎勵 | 管理員依贊助金額發放貨幣並留下紀錄 |
| 可重試的獎勵入帳 | 相同 operation ID 去重，未入帳保留待領 |
| 獎勵包 | 組合貨幣、物品與收藏稱號；可發給離線玩家，之後自行領取 |
| 活動 | 設定期間、每日或全期次數上限、額外權限與簽到條件；由玩家主動領取 |
| 管理視窗 | 建立活動與獎勵包、管理項目和數量、匯入手持物品、發放及核對 |
| Plan | 選用，auto 自動接入，可指定開放欄位 |

## 活動與獎勵包

獎勵包與活動均可由管理視窗建立。`packs.yml`、`activities.yml` 保存設定；迎新活動範例預設關閉。執行 `/reward admin` 開啟獎勵管理，再進入「活動與獎勵包管理」。設定、領取與核對流程見 [活動說明](docs/ACTIVITIES.md)。

玩家使用 `/reward activities` 查看活動、`/reward inbox` 領取待領獎勵。背包不足或依賴暫時不可用時保留尚未完成的項目；已發放項目不會在重試時重發。物品結果無法確認時需管理員核對。稱號領取後加入收藏，不自動換下原稱號。

## 安裝與設定

使用 tokaEconomy 的 depositOnce API；沒有可用經濟服務時獎勵會保留待領。tokaStorage 與 tokaI18n 已包含在 jar 內。

1. 將 jar 放入 plugins，啟動產生設定。
2. 檢查貨幣代碼、時區與獎勵金額。儲存預設 sqlite，也支援 json、yaml；不能只改 backend 就當作完成資料搬遷。
3. 設定 daily.enabled 為 true 開啟簽到，再執行 /reward reload。本插件不讀取其他插件的舊資料格式。

API key 只寫在伺服器的設定檔，勿提交到版本庫。三種儲存的 I/O 在背景序列執行，快取與工作佇列都有上限；達上限拒絕新增，不丟棄舊待領紀錄。

## 指令與權限

| 指令 | 權限 |
| --- | --- |
| `/reward` | 顯示簡介與入口 |
| `/reward menu` | 開啟獎勵首頁，使用 `tokaRewards.use` |
| `/reward history`、`checkins` | 查看獎勵包與簽到紀錄，使用 `tokaRewards.use` |
| `/reward activities`、`activity <ID>` | 查看活動，使用 `tokaRewards.use` |
| `/reward inbox`、`claimpack <領取ID>` | 查看與領取自己的獎勵，使用 `tokaRewards.use` |
| `/reward packitem <獎勵包ID> [數量]` | 匯入主手物品，保留名稱、附魔與 NBT，使用 `tokaRewards.admin` |
| `/reward admin` | 開啟獎勵管理視窗，使用 `tokaRewards.admin` |
| `/reward review [UUID]` | 核對領獎，使用 `tokaRewards.admin` |
| `/reward packgrant <UUID> <獎勵包ID> <發放編號>` | 建立待領獎勵，使用 `tokaRewards.admin`；相同玩家與發放編號不重複建立 |
| `/reward help` | 顯示目前身分可用的指令 |
| /reward status、claim、auto <on\|off> | tokaRewards.use，預設一般玩家 |
| `/reward retry`、`/reward reload` | 重試貨幣入帳或重讀設定，使用 `tokaRewards.admin` |
| /reward sponsor <玩家> <金額> [說明] | tokaRewards.admin |
| /reward grant <UUID> <namespace> <operation> <currency> <amount> | tokaRewards.admin |
| /reward plan status | tokaRewards.admin |
| /reward plan mode <auto\|enable\|disable> | tokaRewards.admin |
| /reward plan fields <all\|none\|欄位...> | tokaRewards.admin |

Plan 預設 mode: auto、fields: all；enable 在 Plan 未就緒時提示，disable 一定不發布。欄位為 streak、total、last-day、automatic、pending、daily（近 14 天每日簽到人數）、ranking（未中斷連續天數前十名），不包含憑證或私人座標。`automatic` 只表示玩家是否啟用登入時自動領取；一般簽到仍是玩家按下視窗按鈕。`total` 顯示為「累計簽到次數」。Plan 自己的玩家頁面閱覽權限仍由 Plan 管理。

## 簽到視窗

每日簽到停用時，視窗顯示原因與關閉按鈕，不查詢投票或提供領取操作。玩家權限在開啟、非同步查詢返回及儲存偏好時都會重新檢查。

每日簽到啟用後，玩家開啟簽到視窗時，上方顯示最後簽到日、連續天數與累計次數。若投票查詢已啟用且有加成設定，再多一行依本月票數算出的加成：已達門檻顯示「本月已投票幾次，簽到金額加成幾倍」，未達門檻顯示還差幾票。

- 已投票（或查不到投票紀錄、投票查詢未啟用）：只有一顆「簽到」按鈕，按下即簽到。
- 還沒投票：多一段提醒與投票網址（有設定時），並有兩顆按鈕。「簽到」直接簽到；「前往投票後，再來簽到」開啟投票與簽到資訊頁：如何投票、今天的票與本月票數、加成規則、簽到數字，以及登入時自動簽到的開關。

## 挖礦獎勵

`ore.enabled` 開啟後生效，需搭配 tokaRegions 與 tokaEconomy。

- 只在 `ore.regions` 列出的區域發放；使用精準採集，或閒置中（需安裝 tokaAnchor）不發放。
- 可得獎勵的方塊：石頭與煤、鐵、金、紅石、石英、鑽石、青金石、綠寶石礦。各自的機率 `chance`（0–300，表示 301 分之幾）與金額範圍 `min`、`max` 設定在 `ore.table`。
- 金額累計後每 `ore.pay-seconds` 秒一次入帳。
- 有 tokaDisplay 時顯示在畫面頂部，否則顯示在聊天室。

## 贊助獎勵

`/reward sponsor <玩家> <金額> [說明]` 依 `金額 × sponsor.per-unit`（無條件捨去）發放 `sponsor.currency`。每次執行發放一次。贊助紀錄寫入 tokaProfiles 的玩家備註；沒有 tokaProfiles 時寫在後台記錄。

Plan 的 `pending` 統計目前僅含原有貨幣獎勵；獎勵包狀態請從待領與核對視窗查看。

## API 與安全重試

資料夾內的 `import-totals.json`（`{"id":"…","totals":{"<UUID>":次數}}`）會在啟動時把其他來源的簽到次數加到累計，同一 id 只套用一次，完成後改名為 `import-totals.done.json`。Main 提供 service、grant、grantPack、planStatusJson、configurePlan；簽到資料以 `service().importProfiles(json)` 匯入。`grantPack(UUID, packId, operation)` 回傳 CompletableFuture<String>，結果為待領編號；供可信插件建立獎勵包，不直接操作玩家背包。匯入只允許 daily 停用時執行，已有資料必須完全一致，衝突不覆寫。匯入格式與 public 方法請見 Main.java、RewardsService.java；回傳 CompletableFuture 的操作為背景工作，操作遊戲世界請切回主執行緒。

同一獎勵必須沿用相同 namespace、operation ID、貨幣及金額；不要在重試時產生新 ID。發獎前先持久化待領紀錄，tokaEconomy 確認入帳後才標為完成。中途重啟會重試原 ID，避免重複入帳。經濟收據隨帳戶保留，不可降版至不支援收據的版本。

## 依賴

### 必要

| 項目 | 用途 |
| --- | --- |
| Nukkit | 伺服器核心 |

### 選用

| 項目 | 用途 |
| --- | --- |
| tokaAnchor | 挖礦獎勵判斷是否閒置 |
| tokaDisplay | 頂端訊息 |
| tokaEconomy | 獎勵入帳（沒有時保留待領） |
| tokaNPC | 由角色領取活動獎勵、開啟獎勵選單 |
| tokaProfiles | 贊助紀錄與稱號收藏；稱號獎勵需 0.6.0 以上 |
| tokaRegions | 挖礦獎勵判斷所在區域 |
| Plan | 統計展示 |

jar 內已包含，不需另外安裝：tokaStorage（GPL-3.0）、tokaI18n（GPL-3.0）、Gson（Apache-2.0）、SnakeYAML（Apache-2.0）、SQLite JDBC（Apache-2.0）、SLF4J（MIT）。

Java 版本見 `pom.xml`。建置：`build.ps1`。

## 授權

以 [GNU General Public License v3.0](LICENSE) 授權。

Copyright © zisunny104 與貢獻者。

## 視窗與紀錄

`/reward menu` 提供每日簽到、活動、待領獎勵、獎勵紀錄及簽到紀錄。稱號收藏依 Profiles 狀態與權限顯示。一般視窗需要 `tokaRewards.use`，管理視窗需要 `tokaRewards.admin`。

`/reward history` 查看獎勵包發放與各項領取狀態，包含尚未領完的獎勵；每日簽到貨幣紀錄由 `/reward checkins` 依月份顯示。每頁最多八筆，日期使用設定的時區。舊簽到發獎紀錄可直接查詢；僅匯入累計次數的資料不會產生逐日紀錄。

`/reward help [頁碼]` 每頁最多六項，依玩家與管理權限顯示可用指令。
