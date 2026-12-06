// 觀看紀錄同步 API 測試 —— 零依賴：node --no-warnings test/api.test.mjs
// 用 node:sqlite 模擬 D1（prepare/bind/first/all/run/batch），跑真正的 schema.sql 與 api.js。
import { DatabaseSync } from 'node:sqlite';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { handleApi } from '../src/api.js';

function makeD1() {
    const db = new DatabaseSync(':memory:');
    db.exec(readFileSync(new URL('../schema.sql', import.meta.url), 'utf8'));
    function stmt(sql, args = []) {
        return {
            sql, args,
            bind(...a) { return stmt(sql, a); },
            async first() { return db.prepare(sql).get(...args) || null; },
            async all() { return { results: db.prepare(sql).all(...args) }; },
            async run() { db.prepare(sql).run(...args); return { success: true }; },
        };
    }
    return {
        prepare: (sql) => stmt(sql),
        async batch(list) {
            db.exec('BEGIN');
            try { list.forEach((s) => db.prepare(s.sql).run(...s.args)); db.exec('COMMIT'); }
            catch (e) { db.exec('ROLLBACK'); throw e; }
        },
    };
}

let env;
async function call(method, path, body, token = env.TOKEN) {
    const init = { method, headers: { authorization: 'Bearer ' + token } };
    if (body !== undefined) { init.body = JSON.stringify(body); init.headers['content-type'] = 'application/json'; }
    const res = await handleApi(new Request('https://h.example' + path, init), env);
    return { status: res.status, data: await res.json() };
}
const sync = (body) => call('POST', '/api/library/sync', body);
const entry = (id, episode, at, extra = {}) => ({ series: { id, title: '劇 ' + id, cover: 'https://img.example.com/a.jpg', badge: '' }, episode, time: 12.5, duration: 60, total: 10, watched: [], at, ...extra });

let passed = 0, failed = 0;
async function test(name, fn) {
    env = { TOKEN: 'secret-token', DB: makeD1() };
    try { await fn(); passed++; console.log('✓', name); }
    catch (e) { failed++; console.log('✗', name, '\n ', e.stack || e); }
}

await test('沒帶或帶錯 token 一律 401', async () => {
    assert.equal((await call('GET', '/api/ping', undefined, 'wrong')).status, 401);
    assert.equal((await call('GET', '/api/ping')).status, 200);
});

await test('較新的進度勝出、集數聯集、同一集沿用 episodeId', async () => {
    await sync({ progress: { 1: entry('1', 3, 200, { episodeId: 'v3', watched: [0, 1] }) } });
    await sync({ progress: { 1: entry('1', 1, 100, { watched: [5] }) } });          // 較舊：不換，但集數併進來
    let r = (await sync({})).data.progress['1'];
    assert.equal(r.episode, 3); assert.deepEqual(new Set(r.watched), new Set([0, 1, 5]));
    await sync({ progress: { 1: entry('1', 3, 300) } });                          // 網頁：同一集、沒 episodeId
    r = (await sync({})).data.progress['1'];
    assert.equal(r.at, 300); assert.equal(r.episodeId, 'v3');
});

await test('刪除墓碑擋住舊進度，之後真的再看就收下', async () => {
    await sync({ progress: { 1: entry('1', 2, 100) } });
    const d = (await sync({ deleted: { 1: 150 } })).data;
    assert.equal(d.progress['1'], undefined); assert.equal(d.deleted['1'], 150);
    await sync({ progress: { 1: entry('1', 2, 100) } });
    assert.equal((await sync({})).data.progress['1'], undefined);
    await sync({ progress: { 1: entry('1', 4, 200) } });
    assert.equal((await sync({})).data.progress['1'].episode, 4);
});

await test('清空：比清空時間舊的全部丟掉', async () => {
    await sync({ progress: { 1: entry('1', 2, 100), 2: entry('2', 2, 300) } });
    const d = (await sync({ clearedAt: 200 })).data;
    assert.deepEqual(Object.keys(d.progress), ['2']); assert.equal(d.clearedAt, 200);
    await sync({ progress: { 1: entry('1', 2, 150) } });
    assert.equal((await sync({})).data.progress['1'], undefined);
});

await test('since 增量：只回之後變動的資料', async () => {
    await sync({ progress: { 1: entry('1', 1, 100) } });
    const first = (await sync({})).data;
    assert.ok(first.rev > 0);
    // 把現有資料的 stamp 調到很久以前，模擬「上次同步之後沒變」
    await env.DB.prepare('UPDATE progress SET stamp = 1').run();
    await sync({ progress: { 2: entry('2', 1, 100) } });
    const next = (await sync({ since: first.rev })).data;
    assert.deepEqual(Object.keys(next.progress), ['2']);
});

await test('壞資料不收：ID 不對、封面指向內網、缺標題', async () => {
    const d = (await sync({ progress: {
        abc: entry('abc', 1, 100),
        2: entry('3', 1, 100),
        4: { ...entry('4', 1, 100), series: { id: '4', title: '', cover: '' } },
        5: entry('5', 1, 100, { series: { id: '5', title: '劇', cover: 'https://192.168.1.2/x.jpg' } }),
    } })).data;
    assert.deepEqual(Object.keys(d.progress), ['5']);
    assert.equal(d.progress['5'].series.cover, '');
});

await test('JSON 壞掉回 400、未知路徑 404', async () => {
    const res = await handleApi(new Request('https://h.example/api/library/sync', { method: 'POST', headers: { authorization: 'Bearer secret-token' }, body: '{oops' }), env);
    assert.equal(res.status, 400);
    assert.equal((await call('GET', '/api/nope')).status, 404);
});

console.log(`\n${passed} passed, ${failed} failed`);
if (failed) process.exit(1);
