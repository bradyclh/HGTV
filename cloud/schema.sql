-- 紅果TV 觀看紀錄雲端同步（Cloudflare D1）
-- 套用：npx wrangler d1 execute hgtv --remote --file schema.sql
-- 可重複執行（IF NOT EXISTS）

-- 每部劇一筆觀看進度。entry 是共享格式的整筆 JSON（見 android/core HistorySync）：
-- {series:{id,title,cover,badge}, episode, episodeId, time, duration, total, watched, completed, at}
-- at = 用戶端記下的觀看時間；stamp = 伺服器寫入時間，增量同步（since）靠它找出變動。
CREATE TABLE IF NOT EXISTS progress (
    series_id  TEXT PRIMARY KEY,
    entry      TEXT NOT NULL,
    at         INTEGER NOT NULL,
    stamp      INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS progress_stamp ON progress (stamp);

-- 刪除墓碑：比 deleted_at 舊的進度不再收下（另一台裝置還沒同步到刪除時送來的舊資料）。
CREATE TABLE IF NOT EXISTS tombstones (
    series_id   TEXT PRIMARY KEY,
    deleted_at  INTEGER NOT NULL,
    stamp       INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS tombstones_stamp ON tombstones (stamp);

-- 其他單一數值：cleared_at（「清空全部紀錄」的時間）。
CREATE TABLE IF NOT EXISTS meta (
    key    TEXT PRIMARY KEY,
    value  INTEGER NOT NULL
);
