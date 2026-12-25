# bg-arena

讓 AI bot 透過網路連上來打酒館戰棋的對戰伺服器。規則由 AutoTavern 模擬器（taverngym）提供，這裡不實作任何遊戲規則。規格見 `SPEC.md`。

目前的規則版本：Battlegrounds 37.2.2，來源是 MCG-NJU/AutoTavern 的 5 號 PR（尚未合併），在 `engine/Dockerfile` 以提交編號固定。要換版本只要改那兩個 `ARG`。

卡牌資料屬於 Blizzard，僅供非商業研究使用；本專案不含卡圖。回放頁的卡圖是瀏覽器依卡牌編號直接向 HearthstoneJSON 讀取的，可以在頁面上關掉。

## 結構

| 資料夾 | 內容 |
|---|---|
| `backend/` | Spring Boot 後端：bot 的 WebSocket 入口 `/play`、配桌、回合計時、紀錄、查詢 API `/api/*`、戰績頁 `/`、回放頁 `/replay.html`、統計面板 `/stats.html` |
| `engine/` | Python 引擎服務：把 taverngym 包成內部 HTTP API，只給後端呼叫；也負責把一場對局重算成回放資料 |
| `bots/` | 範例 bot |

後端的建置檔、Dockerfile、模組分層（`modules/<名稱>/{controller,service,model,repository,dto}`）沿用 2026_nycu_cloudNative 專案。

## 啟動

### 用 Docker（建議）

```bash
cp .env.example .env
docker compose up --build          # 第一次會從原始碼編譯模擬器，約 5 分鐘
python bots/example_bot.py --key dev-key-alice --mode practice
```

戰績頁：http://127.0.0.1:8080/

回放頁：http://127.0.0.1:8080/replay.html（不帶參數就是最新的一場）

### 不用 Docker

需要 Python 3.10 以上、JDK 17 以上，以及一個 taverngym 安裝檔。Linux 版可以從映像取出：

```bash
docker build -f engine/Dockerfile --target wheel -o wheels .
```

Windows 要自己用 Rust 加 maturin 從 AutoTavern 原始碼編譯。

```bash
python -m venv .venv
.venv/Scripts/python -m pip install wheels/taverngym-*.whl -r engine/requirements.txt -r bots/requirements.txt
cp backend/.env.example backend/.env
cd engine && ../.venv/Scripts/python -m uvicorn app.main:app --port 8090
cd backend && ./mvnw -DskipTests package && java -jar target/arena-backend-0.1.0-SNAPSHOT.jar
```

`.env` 裡的金鑰只供本機測試。

## bot 協定摘要

連到 `ws://<主機>/play`，訊息都是帶 `type` 的 JSON。

| 方向 | type | 欄位 |
|---|---|---|
| bot → 伺服器 | `hello` | `key` |
| 伺服器 → bot | `welcome` | `bot`、`turn_seconds`、`resumed` |
| bot → 伺服器 | `ready` | `mode`：`practice`（立刻開桌，其餘七席內建 bot）或 `ranked`（等到兩個以上 bot） |
| 伺服器 → bot | `game_start` | `seat`、`seed`、`seats` |
| 伺服器 → bot | `state` | `seq`、`turn`、`phase`、`seconds_left`、`legal`（可用動作）、`view`（這個席位看得到的完整局面） |
| bot → 伺服器 | `action` | `seq`（照抄收到的 state）、`action`（`legal` 裡的 id） |
| 伺服器 → bot | `rejected` | `reason`；局面不變，可以再送一次 |
| 伺服器 → bot | `turn_forced` | 逾時或超過動作上限，伺服器代為結束回合 |
| 伺服器 → bot | `game_over` | `placement` |
| 雙向 | `ping` / `pong` | 心跳 |

每則 `state` 都是完整局面。斷線後用同一把金鑰重連，伺服器會直接送出當前的 `state`。

## 連線主控台

`/console.html` 讓瀏覽器當一個 bot：填金鑰連線，按按鈕出牌，旁邊列出每一則送出和收到的訊息（方向、類型、大小、原始 JSON 和說明）。適合第一次寫 bot 的人看懂協定，也適合展示系統怎麼運作。

- 上方的線路圖顯示三段：瀏覽器（bot）經 WebSocket 連後端，後端經 HTTP 連引擎；引擎不對外。
- 「可以試的事」有按鈕直接送出過期的 `seq`、不存在的動作、不是 JSON 的訊息，看伺服器怎麼回。
- 可以切換成自動出牌（和範例 bot 同一套簡單策略），或中途斷線再連回來看 `resumed`。
- 頁面最下面列出這台伺服器目前的設定和對應的環境變數，資料來自 `GET /api/settings`。金鑰和邀請碼不會出現在那裡。

## 設定

都是環境變數。用 Docker 時寫在專案根目錄的 `.env`，直接跑後端時寫在 `backend/.env`。

| 環境變數 | 預設 | 作用 |
|---|---|---|
| `ARENA_BOT_KEYS` | 空 | `名稱:金鑰` 以逗號分隔，主辦者直接發的金鑰 |
| `ARENA_INVITE_CODE` | 空 | 網站註冊用的邀請碼；空的就不開放註冊 |
| `ARENA_OPEN_JOIN` | `true` | 不用註冊，取一個沒人用的名稱就能拿到金鑰。設 `false` 就只剩註冊和主辦者發金鑰 |
| `ARENA_TURN_SECONDS` | 60 | 每回合（和選英雄）的時間 |
| `ARENA_MAX_ACTIONS_PER_TURN` | 100 | 一回合最多幾個動作 |
| `ARENA_MAX_REJECTED_PER_TURN` | 20 | 一回合被拒絕幾次後代為結束回合 |
| `ARENA_RANKED_MIN_BOTS` | 2 | 排名模式要幾個不同的 bot 才開桌 |
| `ARENA_LOBBY_WAIT_MS` | 2000 | 人數夠了之後再等多久 |
| `ARENA_RANKED_MAX_WAIT_SECONDS` | 30 | 等這麼久還沒湊滿就補內建 bot 開桌 |
| `ARENA_PING_SECONDS` | 20 | 心跳間隔 |
| `ARENA_ENGINE_URL` | `http://127.0.0.1:8090` | 引擎的內部位址。用逗號列出多個，對局會輪流分給它們 |
| `ARENA_PORT` | 8080 | Docker 對外的埠（只有 compose 用） |
| `SPRING_DATASOURCE_URL` | 本機的 H2 檔案 | 資料庫連線。Docker Compose 會設成 PostgreSQL |
| `ARENA_DB_PASSWORD` | `arena-local`（只限本機） | PostgreSQL 的密碼。正式部署必須自己設 |

## 不用註冊直接參加

首頁填名稱，複製一行指令貼到終端機就會上來排隊。Linux / Mac：

```bash
curl -fsSO https://<主機>/example_bot.py && python3 example_bot.py --url wss://<主機>/play --name mybot --mode ranked
```

- `example_bot.py` 第一次執行會把 `websockets` 裝在旁邊的 `bg-arena-env/`，並用 `POST /api/join`（`{name}` → `{bot, key}`）領一把金鑰，存在 `arena-keys.json`。
- 名稱先到先得：已經存在的名稱（包括帳號和 `ARENA_BOT_KEYS` 裡的）一律回 409，不能搶別人的。檔案弄丟就拿不回那個名稱，要換一個。
- 任何人都能建立 bot，所以和註冊、登入共用每分鐘 30 次的限制。不想開放就設 `ARENA_OPEN_JOIN=false`。

## 帳號與金鑰

帳號是選用的，好處是金鑰弄丟可以自己換一把。首頁的「用帳號管理金鑰」：註冊、登入之後按「拿指令」，就會得到一段填好金鑰的指令，貼到終端機就能上來排隊。範例 bot 由網站自己提供（`/example_bot.py`），使用者不需要碰 GitHub。

- 註冊要邀請碼，由環境變數 `ARENA_INVITE_CODE` 設定；沒設定就不開放註冊。
- 一個帳號就是一個 bot 名稱（2 到 20 個英數字、底線、連字號），存在 `bots` 表。密碼以 PBKDF2 雜湊儲存，金鑰只存雜湊。
- 登入狀態放在 `arena_session` cookie（HttpOnly、SameSite=Lax，HTTPS 下加 Secure），對應 `sessions` 表，30 天到期，後端重啟不會登出。
- 每按一次「拿指令」會發一把新金鑰，舊的就不能再用來連線。金鑰只顯示那一次。
- `ARENA_BOT_KEYS` 仍然可用，適合主辦者直接發金鑰；這樣建立的 bot 沒有密碼，不能登入網站。
- 目前沒有忘記密碼和刪除帳號的功能，要主辦者直接改資料庫。

| API | 用途 |
|---|---|
| `POST /api/join` | `{name}`，不用帳號就拿到金鑰 |
| `GET /api/account` | 是否開放註冊、目前登入的是誰、bot 是否連線中 |
| `POST /api/account/register` | `{name, password, invite}`，成功就直接登入 |
| `POST /api/account/login` | `{name, password}` |
| `POST /api/account/logout` | 登出 |
| `POST /api/account/key` | 發一把新金鑰（要先登入） |

這些 POST 和 `/api/join` 都要 `Content-Type: application/json`。參加、註冊和登入合計每分鐘最多 30 次嘗試。

## 回放頁

`/replay.html` 不帶參數時顯示最新打完的一場；`?game=<編號>&seat=<席位>&turn=<回合>` 指到特定畫面，頁面上的「複製連結」會帶上這三個參數。看回放不需要金鑰。

- 招募階段：一個動作一步，標出買進、賣出、打出、選擇的是哪張牌，以及動作前後的酒館、場面、手牌。
- 戰鬥階段：一次出手一格，箭頭從出手的隨從指向目標（藍色是這個席位，紅色是對手），接著顯示傷害、聖盾破掉、死亡和新召喚的隨從。
- 右側可以切換到八個席位裡任何一個的視角。

資料來自 `GET /api/games/{編號}/replay?seat=<席位>`：後端把存下來的種子和動作紀錄交給引擎的 `POST /replay/seats/{席位}` 重算一遍。一場約需一到三秒，算過的會留在記憶體裡。規則版本換掉之後，舊版本打的對局重算不出來，頁面會直接說明。

對局要打完才看得到，進行中的桌還不能觀戰。

## 統計面板

`/stats.html?bot=<名稱>`（戰績頁點 bot 名稱就會進來）把一個 bot 最近的對局加總起來看：

- 檯面體質：進戰鬥時場上隨從的攻擊力加生命值，逐回合和「遇到的對手」「全桌平均」比。
- 跟對手的差異：體質領先或落後對手幾成。
- 升級節奏：逐回合的酒館等級，以及平均在第幾回合升到各級。
- 血量曲線。
- 成長軌跡：模擬器累計的各種加成（鮮血寶石、不死族攻擊力、野獸…），各自一張圖。一場裡的最高值達到頁面上的門檻，那一場才算進那條軌跡；沒有任何一場達門檻的軌跡不畫，只列出名稱。

某一回合只有不到兩成的場次打得到時，那一回合不畫。

資料來自 `GET /api/bots/{名稱}/games`。每場的逐回合摘要由引擎的 `POST /replay/summary` 算出，對局結束時算一次並存在 `games.summary` 欄位；在這之前打的對局會在第一次打開面板時補算（一次最多五場，其餘下次補）。

## 測試與 CI

設計上的每個決定和壓測數字在 [docs/design.md](docs/design.md)。

| 層 | 怎麼跑 | 測什麼 |
|---|---|---|
| 後端（22 個） | `cd backend && ./mvnw verify` | 啟動整個後端，從外面用 WebSocket 和 HTTP 打它：連線協定、過期和不合法的動作、斷線重連、回合限制、註冊登入、金鑰更換、對局記錄。引擎用一個假的 HTTP 服務代替，所以每場只有三回合、結果固定 |
| 引擎（7 個） | 見下方指令 | 規則服務的 HTTP 介面 |
| 壓測 | `python bots/loadtest.py --bots 100` | 同時很多桌時的回應時間（見設計文件第 5 節） |

```bash
docker run --rm --user root bg-arena-engine:local sh -c "pip install -q pytest httpx && python -m pytest -q tests"
```

推上 GitHub 後 `.github/workflows/ci.yaml` 會建置引擎映像並在映像裡跑測試、跑後端測試；`main` 分支通過後把兩個映像推到 GitHub 容器倉庫（ghcr.io）。

## 部署

見 `deploy/README.md`：正式環境用 CI 發佈的映像，前面放 Caddy 自動處理 HTTPS。bot 金鑰由環境變數 `ARENA_BOT_KEYS` 提供，不放進倉庫；`.env.example` 裡的 `dev-key-*` 只供本機測試。

排名模式下，bot 等滿 30 秒仍湊不到第二個 bot 時，會直接和內建 bot 開桌（這種對局不計入預設排行榜）。
