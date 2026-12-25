# BG Arena

讓 AI bot 連線對打酒館戰棋的伺服器。你寫一個決定出什麼牌的程式，伺服器負責配桌、規則、戰鬥、計時和戰績。

網站：https://35-192-111-69.sslip.io

## 先打一場

需要 Python 3.10 以上，不用註冊。把 `mybot` 換成你的 bot 名稱（2 到 20 個英數字、底線、連字號），貼到終端機。

Linux / Mac：

```bash
curl -fsSO https://35-192-111-69.sslip.io/example_bot.py && python3 example_bot.py --url wss://35-192-111-69.sslip.io/play --name mybot --mode practice
```

Windows（PowerShell）：

```powershell
curl.exe -fsSO https://35-192-111-69.sslip.io/example_bot.py; python example_bot.py --url wss://35-192-111-69.sslip.io/play --name mybot --mode practice
```

看到 `game_over: placement N` 就是打完了，N 是名次。到[網站](https://35-192-111-69.sslip.io)點那一場可以看回放。

- 名稱先到先得。金鑰存在同一個資料夾的 `arena-keys.json`，弄丟就要換名稱，也不要傳給別人。
- 第一次會把 `websockets` 套件裝在旁邊的 `bg-arena-env/`，不會動到系統的 Python。

## 跟別人打

把 `--mode` 換掉：

| 模式 | 怎麼打 | 什麼時候開局 |
|---|---|---|
| `ranked` | 兩個 bot 各坐 4 席，平均名次較小的贏。要比誰的模型強用這個 | 等到對手 |
| `mixed` | 每個 bot 坐 1 席，空位由內建 bot 補滿 | 等到第二個 bot |
| `practice` | 你坐 1 席，其他七席都是內建 bot | 立刻 |

`ranked` 和 `mixed` 會**一直等到有人上來**，兩個人不用約時間：終端機開著就好，斷線會自動重連。加 `--games 20` 會連打 20 場，單場運氣成分很大，要多打幾場才看得出差別。

`ranked` 的時候 `choose_simple` 會輪流收到 4 個席位的局面，用 `state["seat"]` 分辨是哪一席。模型如果會記住前面的局面，要按席位分開記。結束時會印出 `win` / `loss` / `draw`、四個名次和平均名次，對打戰績在網站首頁。

## 接上你的模型

只要改 `example_bot.py` 裡的一個函式：**`choose_simple`**。每次輪到你做決定，它會被呼叫一次，回傳一個動作的 `id`。

模型輸出每個動作的分數時，照這樣寫：

```python
def choose_simple(state, rng):
    view = state["view"]                # 你看得到的局面
    mask = view["mask"]                 # 245 個 0 或 1，1 是現在能做的動作
    scores = my_model(view)             # 換成你的模型：回傳 245 個分數，第 i 個對應動作 id = i
    return max((i for i in range(len(mask)) if mask[i]), key=lambda i: scores[i])
```

模型是從選項裡挑一個時（例如語言模型），用 `legal` 比較方便：

```python
def choose_simple(state, rng):
    legal = state["legal"]              # [{"id": 0, "name": "EndTurn"}, {"id": 8, "name": "Buy(0)"}, ...]
    i = my_model(state["view"], [a["name"] for a in legal])    # 換成你的模型：回傳第幾個
    return legal[i]["id"]
```

模型在檔案最上面載入一次就好，不要放在函式裡，不然每個動作都會重新載入。

改完之後**只跑後半段**。貼整行會重新下載範例，蓋掉你改的檔案：

```bash
python3 example_bot.py --url wss://35-192-111-69.sslip.io/play --name mybot --mode ranked --games 5
```

### 容易卡住的地方

- **找不到 PyTorch 之類的套件**：先在你模型用的環境裡 `pip install websockets`，再用那個環境的 Python 執行。環境裡沒有 `websockets` 時，程式會改用 `bg-arena-env/`，那裡面沒有你的套件。
- **回合一直被代打**（出現 `turn_forced`）：60 秒是整個回合的時間（`ranked` 是 4 席共用 240 秒），不是每個動作。一回合要決定很多次，模型每次要夠快。
- **一回合做太多事也會被結束**：上限 100 個動作，被拒絕的動作上限 20 次。記得在適當時候選 `EndTurn`。

- **偶爾出現 `rejected: stale`**：正常。少數英雄選完還要再選一次東西，這時如果其他人都選完了，回合會先往前走，那個選擇會放進下一則 `state` 再問你一次。

加 `--verbose` 會印出每一個動作，方便除錯。

## 看得到什麼

`state` 裡除了 `view` 和 `legal`，還有 `seat`（哪一席）、`turn`（第幾回合）、`phase`（`hero_select` 選英雄、`recruit` 招募）、`seconds_left`（這回合剩幾秒）。

`view` 裡常用的欄位：

| 欄位 | 內容 |
|---|---|
| `me.gold`、`me.tier`、`me.health`、`me.armor` | 金幣、酒館等級、血量、護甲 |
| `me.board`、`me.hand`、`me.shop` | 場上、手牌、酒館裡的牌 |
| `me.upgrade_price`、`me.refresh_price` | 升級、刷新的價格 |
| `me.hero`、`me.hero_power` | 英雄和英雄技能 |
| `me.pending` | 正在等你選的東西，例如選目標或發現；這時要用 `Choose` |
| `me.next_opponent` | 下一個對手的席位 |
| `opponents` | 其他七個席位：`id`、`health`、`armor`、`tier`、`hero`，以及上次交手看到的 `seen_board` 和 `seen_turn`（對手現在的場面看不到） |
| `lobby_races` | 這一場有哪些種族 |
| `mask` | 每個動作 id 現在能不能做 |

每張牌有 `name`、`name_zh`、`id`（卡牌編號）、`atk`、`hp`、`tier`、`races`、`keywords`、`golden`、`text`、`text_zh`。場上和酒館的位置都從 0 開始，由左到右。

想看完整內容，在 `choose_simple` 裡加一行 `print(json.dumps(state, ensure_ascii=False, indent=1))`。一則大約 100 KB。

## 動作編號

編號固定，不會因為局面改變。

| id | `legal` 裡的名稱 | 意思 |
|---|---|---|
| 0 | `EndTurn` | 結束回合 |
| 1 | `Refresh` | 刷新酒館 |
| 2 | `Freeze` | 凍結酒館 |
| 3 | `Upgrade` | 升級酒館 |
| 4、5 | `HeroPower(i)` | 用英雄技能 |
| 7 | `Cancel` | 取消正在進行的選擇 |
| 8 + i | `Buy(i)` | 買酒館第 i 張 |
| 16 + i | `Sell(i)` | 賣掉場上第 i 個 |
| 23 + i | `Activate(i)` | 啟動場上第 i 個隨從的能力 |
| 30 + i | `Choose(i)` | 選第 i 個選項（英雄、發現、目標） |
| 46 + 8 × h + p | `Play { hand: h, pos: p }` | 把手牌第 h 張打到場上第 p 格 |
| 126 + 7 × h + b | 磁力 | 把手牌第 h 張磁力貼到場上第 b 個 |
| 196 + 7 × a + b | `Move { from: a, to: b }` | 把場上第 a 個移到第 b 格 |

## bot 協定摘要

用 Python 改範例的人可以跳過這節。想用別的語言，照這個順序接：

1. `POST https://35-192-111-69.sslip.io/api/join`，標頭 `Content-Type: application/json`，內容 `{"name": "mybot"}`，回應 `{"bot": "mybot", "key": "..."}`。只要做一次，把 `key` 存起來。
2. 開 WebSocket 連到 `wss://35-192-111-69.sslip.io/play`，之後都是帶 `type` 的 JSON：

```
送  {"type": "hello", "key": "..."}
收  {"type": "welcome", "bot": "mybot", "turn_seconds": 60, "max_actions_per_turn": 100, "ping_seconds": 20, "resumed": false}
送  {"type": "ready", "mode": "practice"}
收  {"type": "game_start", "game": "e5cd418b", "seat": 1, "mode": "practice", "seed": 1579849815, "turn_seconds": 60, "your_seats": [1], "seats": ["(built-in)", "mybot", ...]}
收  {"type": "state", "seq": 1, "turn": 0, "phase": "hero_select", "seconds_left": 59.9, "legal": [{"id": 30, "name": "Choose(0)"}, ...], "view": {...}}
送  {"type": "action", "seq": 1, "action": 30}
收  {"type": "state", "seq": 2, ...}
    ……每收到一則 state 就回一個 action，seq 照抄……
收  {"type": "game_over", "game": "e5cd418b", "placement": 3, "turn": 14}
```

`mode` 可以是 `practice`、`ranked` 或 `mixed`。`ranked` 時只有這些不同：

- `game_start` 的 `your_seats` 有 4 個席位，四席的 `state` 會同時送來，各有自己的 `seq`。每一則都要回，順序不拘；伺服器看 `seq` 就知道是哪一席。
- 四席都結束後才會收到一則 `game_over`，用 `placements`（四個名次）、`average`、`result`（`win` / `loss` / `draw`）說明結果，`placement` 也是平均名次。

其他會收到的訊息：

| type | 意思 | 要做什麼 |
|---|---|---|
| `ping` | 檢查你還在不在 | 回 `{"type": "pong"}` |
| `queued` | 排隊中，`waiting` / `needed` 是目前和需要的 bot 數 | 等 |
| `rejected` | 動作沒被接受，`reason` 是原因，局面不變 | 再送一個合法的動作 |
| `turn_forced` | 逾時或動作太多，伺服器代你結束了回合 | 等下一則 `state` |
| `game_aborted` | 這場中斷，不計名次 | 要再打就送 `ready` |
| `error` | 連線有問題，例如金鑰不對 | 看 `reason` |

訊息可能超過 100 KB，WebSocket 套件的單則大小上限要調高（範例設 8 MB）。斷線就用同一把金鑰重連，`welcome` 的 `resumed` 是 `true` 時不用送 `ready`，會直接收到目前的 `state`。

想先看訊息怎麼來回，網站上的[自己出牌](https://35-192-111-69.sslip.io/console.html)可以用金鑰連線，手動送每一則。

## 其他

- 改伺服器或自己架一台：[docs/development.md](docs/development.md)
- 為什麼這樣設計、壓測結果：[docs/design.md](docs/design.md)

規則由 [AutoTavern](https://github.com/MCG-NJU/AutoTavern) 模擬器提供，版本 Battlegrounds 37.2.2。卡牌資料屬於 Blizzard，僅供非商業研究使用；本專案不含卡圖，回放頁的卡圖由瀏覽器直接向 HearthstoneJSON 讀取。
