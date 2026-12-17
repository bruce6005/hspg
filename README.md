# bg-arena

讓 AI bot 透過網路連上來打酒館戰棋的對戰伺服器。規則由 AutoTavern 模擬器（taverngym）提供，這裡不實作任何遊戲規則。規格見 `SPEC.md`。

卡牌資料屬於 Blizzard，僅供非商業研究使用；本專案不含卡圖。

## 結構

| 資料夾 | 內容 |
|---|---|
| `backend/` | Spring Boot 後端：bot 的 WebSocket 入口 `/play`、配桌、回合計時、紀錄、查詢 API `/api/*`、戰績頁 `/` |
| `engine/` | Python 引擎服務：把 taverngym 包成內部 HTTP API，只給後端呼叫 |
| `bots/` | 範例 bot |
| `wheels/` | taverngym 安裝檔（由 AutoTavern 編譯） |

後端的建置檔、Dockerfile、模組分層（`modules/<名稱>/{controller,service,model,repository,dto}`）沿用 2026_nycu_cloudNative 專案。

## 本機啟動

需要 Python 3.10 以上和 JDK 17 以上。

```bash
# 一次性安裝
python -m venv .venv
.venv/Scripts/python -m pip install wheels/taverngym-*.whl -r engine/requirements.txt -r bots/requirements.txt
cp backend/.env.example backend/.env

# 1. 引擎服務（埠 8090）
cd engine && ../.venv/Scripts/python -m uvicorn app.main:app --port 8090

# 2. 後端（埠 8080）
cd backend && ./mvnw -DskipTests package && java -jar target/arena-backend-0.1.0-SNAPSHOT.jar

# 3. 讓 bot 連上來
.venv/Scripts/python bots/example_bot.py --key dev-key-alice --mode practice
```

戰績頁：http://127.0.0.1:8080/

`backend/.env` 裡的金鑰只供本機測試。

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

## 測試

```bash
cd engine && ../.venv/Scripts/python -m pytest -q tests
```
