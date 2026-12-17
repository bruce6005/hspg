# bg-arena

讓 AI bot 透過網路連上來打酒館戰棋的對戰伺服器。規則由 AutoTavern 模擬器（taverngym）提供，這裡不實作任何遊戲規則。規格見 `SPEC.md`。

目前的規則版本：Battlegrounds 37.2.2，來源是 MCG-NJU/AutoTavern 的 5 號 PR（尚未合併），在 `engine/Dockerfile` 以提交編號固定。要換版本只要改那兩個 `ARG`。

卡牌資料屬於 Blizzard，僅供非商業研究使用；本專案不含卡圖。

## 結構

| 資料夾 | 內容 |
|---|---|
| `backend/` | Spring Boot 後端：bot 的 WebSocket 入口 `/play`、配桌、回合計時、紀錄、查詢 API `/api/*`、戰績頁 `/` |
| `engine/` | Python 引擎服務：把 taverngym 包成內部 HTTP API，只給後端呼叫 |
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

## 測試與 CI

```bash
docker run --rm --user root bg-arena-engine:local sh -c "pip install -q pytest httpx && python -m pytest -q tests"
```

推上 GitHub 後 `.github/workflows/ci.yaml` 會建置引擎映像並在映像裡跑測試、編譯後端；`main` 分支通過後把兩個映像推到 GitHub 容器倉庫（ghcr.io）。

## 部署

見 `deploy/README.md`：正式環境用 CI 發佈的映像，前面放 Caddy 自動處理 HTTPS。bot 金鑰由環境變數 `ARENA_BOT_KEYS` 提供，不放進倉庫；`.env.example` 裡的 `dev-key-*` 只供本機測試。

排名模式下，bot 等滿 30 秒仍湊不到第二個 bot 時，會直接和內建 bot 開桌（這種對局不計入預設排行榜）。
