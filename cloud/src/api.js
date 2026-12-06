// 紅果TV 觀看紀錄同步 API（Cloudflare Worker + D1）
//
// 所有 /api/* 都要 Authorization: Bearer <TOKEN>（wrangler secret put TOKEN）。
// 這個檔案不 import 任何 Worker 專屬模組，node 測試可以直接載入（見 test/api.test.mjs）。
//
// 協定與 Mac 網頁服務的 POST /api/library/sync 相同（規則見 android/core HistorySync）：
//   請求 {progress:{id:entry}, deleted:{id:時間}, clearedAt, since}
//   回應 {progress, deleted, clearedAt, rev}
// 合併：同一部劇取 at 較新的；已看集數取聯集；被刪除或清空蓋過（at 不比它新）的不收。
// since = 上次回應的 rev：只回在那之後變動的資料（D1 免費方案按讀取列數計費）。

const JSON_HEADERS = { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' };
const SERIES_ID = /^[0-9]{1,30}$/;
const EPISODE_ID = /^[A-Za-z0-9_-]{1,64}$/;
const MAX_ROWS = 2000;       // 一次請求最多收幾筆進度 / 墓碑
const MAX_WATCHED = 2000;
const MAX_BODY = 2 * 1024 * 1024;
const OVERLAP = 10_000;      // 增量查詢往回多看 10 秒，蓋掉同一毫秒內並行寫入的競態（重送是冪等的）
const CHUNK = 90;            // D1 單一查詢的參數上限是 100

export class HttpError extends Error {
    constructor(status, message) { super(message); this.status = status; }
}

function json(data, status = 200) {
    return new Response(JSON.stringify(data), { status, headers: JSON_HEADERS });
}

// 常數時間比較，避免以回應時間逐字猜 token
function safeEqual(a, b) {
    if (typeof a !== 'string' || typeof b !== 'string' || a.length !== b.length) return false;
    let diff = 0;
    for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
    return diff === 0;
}

function checkAuth(request, env) {
    if (!env.TOKEN) throw new HttpError(500, '伺服器尚未設定 TOKEN（wrangler secret put TOKEN）');
    const m = /^Bearer\s+(.+)$/i.exec(request.headers.get('authorization') || '');
    if (!m || !safeEqual(m[1].trim(), env.TOKEN)) throw new HttpError(401, 'token 錯誤');
}

async function readJson(request) {
    const text = await request.text();
    if (text.length > MAX_BODY) throw new HttpError(413, '資料太大');
    try { const v = JSON.parse(text); if (v && typeof v === 'object' && !Array.isArray(v)) return v; } catch { /* 下面統一回錯 */ }
    throw new HttpError(400, 'JSON 格式錯誤');
}

const time = (v) => (Number.isSafeInteger(v) && v > 0 && v < 4_102_444_800_000 ? v : 0);
const clamp = (v, lo, hi, dflt) => (typeof v === 'number' && Number.isFinite(v) ? Math.min(hi, Math.max(lo, v)) : dflt);
const text = (v, max) => (typeof v === 'string' ? v.replace(/[\u0000-\u001f\u007f]/g, ' ').slice(0, max) : '');

/** 封面只收公開的 https 網址（擋 localhost、IP、內網域名、帶帳密的網址），否則空字串。 */
function cover(v) {
    try {
        if (typeof v !== 'string' || v.length > 2048) return '';
        const u = new URL(v);
        const host = u.hostname.toLowerCase();
        if (u.protocol !== 'https:' || u.username || u.password || !host || /^[0-9.]+$/.test(host) || host.includes(':') ||
            host === 'localhost' || host.endsWith('.local') || host.endsWith('.lan')) return '';
        return v;
    } catch { return ''; }
}

/** 整理一筆外來進度；格式不對回 null。 */
export function cleanEntry(id, e) {
    if (!SERIES_ID.test(id) || !e || typeof e !== 'object') return null;
    const s = e.series;
    if (!s || s.id !== id) return null;
    const title = text(s.title, 200);
    const at = time(e.at);
    if (!title.trim() || !at) return null;
    const watched = Array.isArray(e.watched) ? e.watched.filter((n) => Number.isInteger(n) && n >= 0 && n <= 100_000).slice(-MAX_WATCHED) : [];
    const out = {
        series: { id, title, cover: cover(s.cover), badge: text(s.badge, 50) },
        episode: Math.trunc(clamp(e.episode, 0, 100_000, 0)),
        time: clamp(e.time, 0, 604_800, 0),
        duration: clamp(e.duration, 0, 604_800, 0),
        total: Math.trunc(clamp(e.total, 0, 100_000, 0)),
        watched,
        at,
    };
    if (typeof e.episodeId === 'string' && EPISODE_ID.test(e.episodeId)) out.episodeId = e.episodeId;
    if (typeof e.completed === 'boolean') out.completed = e.completed;
    return out;
}

/** 與 Mac 端 UserLibrary.mergeProgress 同一套：取較新的、集數聯集、同一集沿用已知的 episodeId。 */
export function mergeEntry(old, entry) {
    if (!old) return entry;
    const newer = entry.at > old.at ? { ...entry } : { ...old };
    newer.watched = [...new Set([...(old.watched || []), ...(entry.watched || [])])].slice(-MAX_WATCHED);
    if (newer.at === entry.at && entry.at > old.at && !entry.episodeId && old.episodeId && old.episode === entry.episode) newer.episodeId = old.episodeId;
    return newer;
}

async function lookup(db, table, column, ids) {
    const found = new Map();
    for (let i = 0; i < ids.length; i += CHUNK) {
        const part = ids.slice(i, i + CHUNK);
        const { results } = await db.prepare(`SELECT series_id, ${column} AS v FROM ${table} WHERE series_id IN (${part.map(() => '?').join(',')})`).bind(...part).all();
        results.forEach((r) => found.set(r.series_id, r.v));
    }
    return found;
}

async function sync(env, body) {
    const db = env.DB;
    const now = Date.now();
    const writes = [];
    const meta = await db.prepare("SELECT value FROM meta WHERE key = 'cleared_at'").first();
    let clearedAt = meta ? meta.value : 0;
    const incomingClear = time(body.clearedAt);
    if (incomingClear > clearedAt) {
        clearedAt = incomingClear;
        writes.push(db.prepare("INSERT INTO meta (key, value) VALUES ('cleared_at', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value").bind(clearedAt));
        writes.push(db.prepare('DELETE FROM progress WHERE at <= ?').bind(clearedAt));
    }

    // 墓碑：先併刪除，後面的進度判斷用合併後的。
    const deleted = body.deleted && typeof body.deleted === 'object' ? body.deleted : {};
    const progress = body.progress && typeof body.progress === 'object' ? body.progress : {};
    const deleteIds = Object.keys(deleted).filter((id) => SERIES_ID.test(id) && time(deleted[id])).slice(0, MAX_ROWS);
    const progressIds = Object.keys(progress).filter((id) => SERIES_ID.test(id)).slice(0, MAX_ROWS);
    const tombs = await lookup(db, 'tombstones', 'deleted_at', [...new Set([...deleteIds, ...progressIds])]);
    for (const id of deleteIds) {
        const at = time(deleted[id]);
        if (at <= (tombs.get(id) || 0)) continue;
        tombs.set(id, at);
        writes.push(db.prepare('INSERT INTO tombstones (series_id, deleted_at, stamp) VALUES (?, ?, ?) ON CONFLICT(series_id) DO UPDATE SET deleted_at = excluded.deleted_at, stamp = excluded.stamp').bind(id, at, now));
        writes.push(db.prepare('DELETE FROM progress WHERE series_id = ? AND at <= ?').bind(id, at));
    }

    // 進度：只讀這次送來的那幾部，有變才寫。
    const existing = await lookup(db, 'progress', 'entry', progressIds);
    for (const id of progressIds) {
        const entry = cleanEntry(id, progress[id]);
        if (!entry || entry.at <= clearedAt || entry.at <= (tombs.get(id) || 0)) continue;
        let old = null;
        try { old = existing.has(id) ? JSON.parse(existing.get(id)) : null; } catch { old = null; }
        if (old && (old.at <= clearedAt || old.at <= (tombs.get(id) || 0))) old = null;
        const merged = mergeEntry(old, entry);
        const value = JSON.stringify(merged);
        if (old && value === JSON.stringify(old)) continue;
        writes.push(db.prepare('INSERT INTO progress (series_id, entry, at, stamp) VALUES (?, ?, ?, ?) ON CONFLICT(series_id) DO UPDATE SET entry = excluded.entry, at = excluded.at, stamp = excluded.stamp').bind(id, value, merged.at, now));
    }
    if (writes.length) await db.batch(writes);

    // 回應：since 之後變動的進度與墓碑（since 為 0 就是整份）。
    const since = time(body.since);
    const from = since ? since - OVERLAP : 0;
    const rows = (await db.prepare('SELECT series_id, entry FROM progress WHERE stamp >= ?').bind(from).all()).results;
    const tombRows = (await db.prepare('SELECT series_id, deleted_at FROM tombstones WHERE stamp >= ?').bind(from).all()).results;
    const out = { progress: {}, deleted: {}, clearedAt, rev: now };
    rows.forEach((r) => { try { out.progress[r.series_id] = JSON.parse(r.entry); } catch { /* 壞資料跳過 */ } });
    tombRows.forEach((r) => { out.deleted[r.series_id] = r.deleted_at; });
    return out;
}

export async function handleApi(request, env) {
    try {
        const url = new URL(request.url);
        checkAuth(request, env);
        if (url.pathname === '/api/ping' && request.method === 'GET') return json({ ok: true });
        if (url.pathname === '/api/library/sync' && request.method === 'POST') return json(await sync(env, await readJson(request)));
        if (url.pathname === '/api/library' && request.method === 'GET') return json(await sync(env, {}));
        throw new HttpError(404, '找不到介面');
    } catch (e) {
        if (e instanceof HttpError) return json({ error: e.message }, e.status);
        console.error(e);
        return json({ error: '伺服器錯誤' }, 500);
    }
}
