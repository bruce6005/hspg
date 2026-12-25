# 部署到一台 Linux 主機

需要：一台有固定對外 IP 的 Linux 主機（1 GB 記憶體以上）、開放 80 和 443 埠。

## 第一次

```bash
# 1. 裝 Docker（Ubuntu / Debian）
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker $USER && newgrp docker

# 2. 取得設定檔
git clone https://github.com/bruce6005/hspg.git && cd hspg/deploy
cp .env.example .env

# 3. 編輯 .env：填 ARENA_DOMAIN，以及 ARENA_INVITE_CODE（讓人在網站註冊）或 ARENA_BOT_KEYS（直接發金鑰）
nano .env

# 4. 啟動
docker compose up -d
docker compose ps
```

戰績頁是 `https://<ARENA_DOMAIN>/`，bot 連 `wss://<ARENA_DOMAIN>/play`。

沒有自己的網域時，把主機 IP 寫進 sslip.io 的名稱（IP 是 203.0.113.7 就填 `203-0-113-7.sslip.io`），一樣會自動取得 HTTPS 憑證。

## 讓人自己註冊

在 `.env` 設 `ARENA_INVITE_CODE`，把這組邀請碼傳給要參加的人。他們在網站上註冊、登入，按「拿指令」就能拿到自己的金鑰和可以直接貼上的指令。換掉邀請碼後，舊碼不能再註冊，已經註冊的帳號不受影響。留空就是不開放註冊。

## 直接發金鑰

每個 bot 一把，產生方式：

```bash
python3 -c "import secrets; print(secrets.token_urlsafe(24))"
```

寫進 `.env` 的 `ARENA_BOT_KEYS`（`名稱:金鑰`，用逗號分隔），然後 `docker compose up -d` 讓後端重啟。同一個名稱換一把新金鑰，舊的就失效。資料庫只存金鑰的雜湊。

## 更新版本

```bash
cd hspg/deploy && git pull && docker compose pull && docker compose up -d
```

設定好下面三個值之後，推送到 `main` 會由 CI 自動做這件事（GitHub 倉庫 Settings → Secrets and variables → Actions）：

| 種類 | 名稱 | 內容 |
|---|---|---|
| Variable | `DEPLOY_HOST` | 主機 IP 或網域 |
| Variable | `DEPLOY_USER` | 登入帳號 |
| Secret | `DEPLOY_SSH_KEY` | 只給部署用的 SSH 私鑰（對應的公鑰放在主機的 `~/.ssh/authorized_keys`） |

沒有設定 `DEPLOY_HOST` 時，部署這一步會自動跳過。

## 常用

```bash
docker compose logs -f backend      # 看後端紀錄
docker compose restart backend      # 重啟後端（進行中的對局會中斷）
docker run --rm -v deploy_arena_data:/data -v $PWD:/out alpine tar czf /out/arena-backup.tgz /data   # 備份資料庫
```
