// 紅果TV 觀看紀錄同步 Worker 入口：/api/* 交給 api.js，其他路徑一律 404（沒有網頁，只給電視與 Mac 同步用）
import { handleApi } from './api.js';

export default {
    async fetch(request, env) {
        const url = new URL(request.url);
        if (url.pathname.startsWith('/api/')) return handleApi(request, env);
        return new Response('紅果TV 觀看紀錄同步服務', { status: 404, headers: { 'content-type': 'text/plain; charset=utf-8' } });
    },
};
