# 紅果TV 觀看紀錄雲端同步

電視與網頁版共用同一份觀看紀錄，存在自己的 Cloudflare Worker + D1。Mac 關機時電視照樣同步；Mac 開機後自動補齊。

```
電視 ──HTTPS + Bearer──▶ Worker + D1 ◀──HTTPS + Bearer── Mac 網頁服務 ◀── 家裡的瀏覽器
```

- **Worker**（`src/worker.js` → `src/api.js`）：只有 `/api/*`，全部要 `Authorization: Bearer <TOKEN>`
  - `POST /api/library/sync`：協定與 Mac 網頁服務相同（規則在 `android/core` 的 `HistorySync`）
  - `GET /api/library`：整份紀錄（除錯用）、`GET /api/ping`：測試 TOKEN
- **D1**（`schema.sql`）：`progress`（每部劇一筆）、`tombstones`（刪除時間）、`meta`（清空時間）
- **合併**：同一部劇取較新的；已看集數取聯集；被刪除或清空蓋過的舊紀錄不收
- **增量**：回應帶 `rev`，下次帶 `since=rev` 只回之後變動的；用戶端也只送改過的（免費方案按讀寫列數計）

## 部署（一次）

```bash
cd cloud
npm install
npx wrangler login
cp wrangler.toml wrangler.local.toml               # 本機設定，不進 git（repo 是公開的）
npx wrangler d1 create hgtv                       # 把 database_id 貼到 wrangler.local.toml
npx wrangler d1 execute hgtv --remote --file schema.sql --config wrangler.local.toml
npm run deploy                                    # = wrangler deploy --config wrangler.local.toml
npx wrangler secret put TOKEN --config wrangler.local.toml   # 一組長的隨機字串，例如 openssl rand -hex 32
```

`wrangler.toml` 只放 placeholder：database_id、Worker 網址、TOKEN 都不要提交。

配對連結＝`https://hgtv-sync.<子網域>.workers.dev/#t=<TOKEN>`。

## 連接裝置

- **Mac 網頁服務**：寫進 `~/.hgtv-web/cloud.json`（`{"link": "<配對連結>"}`，權限 600），再 `tools/web.sh --restart --host 0.0.0.0`。
  也可用 `--cloud-link` 參數或環境變數 `HGTV_CLOUD_LINK`。網頁「我的」頁會顯示同步狀態。
- **電視**：設定 → 片單與裝置 → 觀看紀錄同步 → 手機貼上（掃 QR 碼後貼配對連結）。

## 換 TOKEN

`npx wrangler secret put TOKEN --config wrangler.local.toml` 設新的，再更新 Mac 的 `cloud.json` 與電視的配對連結；舊 TOKEN 立刻失效。

## 測試

```bash
npm test      # node:sqlite 模擬 D1，跑真正的 schema.sql 與 api.js
```
