// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.web

import com.hgtv.star.core.HistorySync
import com.hgtv.star.core.LibraryRules
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 每位登入者（Cloudflare Access 的 email）自己的收藏、觀看進度與播放設定。
 *
 * 一人一個 JSON 檔（`{dataDir}/users/{sha256(email)}.json`），格式與網頁前端的本機紀錄相同：
 *
 * ```
 * { "email": "...", "favorites": [{id,title,cover,badge}], "progress": {"<劇集 ID>": {series,episode,time,duration,total,watched,at}},
 *   "settings": {quality,rate,danmaku,autoNext,volume}, "settingsAt": 0,
 *   "deleted": {"<劇集 ID>": 刪除時間}, "clearedAt": 0 }
 * ```
 *
 * 區域網路直接連線（沒經過 Cloudflare）的請求共用 [HOME] 這一份：電視（`POST library/sync`）
 * 與家裡各台瀏覽器看到的是同一份觀看紀錄。刪除與清空留下時間（墓碑），比它舊的進度不會再被同步回來；
 * 規則在 core 的 [HistorySync]，電視那端用同一套。
 *
 * 寫入都是「單筆操作」而不是整份覆蓋：兩台裝置同時在看時，各自的進度不會互相蓋掉；
 * 同一部劇的進度以 `at`（更新時間）較新的為準。
 */
class UserLibrary(private val dir: File) {
    private val cache = HashMap<String, JSONObject>()
    private val idPattern = LibraryRules.SERIES_ID

    fun get(email: String): JSONObject = synchronized(this) { JSONObject(load(email).toString()) }

    fun putProgress(email: String, id: String, entry: JSONObject) = update(email) { doc ->
        val clean = cleanProgress(id, entry) ?: return@update
        mergeProgress(doc, id, clean)
    }

    fun deleteProgress(email: String, id: String) = update(email) { doc ->
        if (!id.matches(idPattern)) return@update
        doc.getJSONObject("progress").remove(id)
        setTombstones(doc, tombstones(doc).delete(id, System.currentTimeMillis()))
    }

    fun clearProgress(email: String) = update(email) { doc ->
        doc.put("progress", JSONObject())
        setTombstones(doc, tombstones(doc).clear(System.currentTimeMillis()))
    }

    /**
     * 電視的整份同步：先併墓碑（刪掉被蓋過的進度），再逐部併進度（較新的為準、被刪過的不收）。
     * 回傳整份最新紀錄，電視再用同一套規則併回本機。
     */
    fun sync(email: String, body: JSONObject) = update(email) { doc ->
        val merged = tombstones(doc).merge(HistorySync.Tombstones.decode(body))
        setTombstones(doc, merged)
        val progress = doc.getJSONObject("progress")
        progress.keySet().filter { !merged.keeps(it, progress.optJSONObject(it)?.optLong("at") ?: 0) }.forEach(progress::remove)
        body.optJSONObject("progress")?.let { incoming ->
            for (id in incoming.keySet().take(MAX_PROGRESS)) incoming.optJSONObject(id)?.let { cleanProgress(id, it) }?.let { mergeProgress(doc, id, it) }
        }
    }

    fun putFavorite(email: String, series: JSONObject) = update(email) { doc ->
        val clean = cleanSeries(series) ?: return@update
        doc.put("favorites", JSONArray(LibraryRules.unionFirst(listOf(clean), doc.getJSONArray("favorites").objects(), MAX_FAVORITES) { it.optString("id") }))
    }

    fun deleteFavorite(email: String, id: String) = update(email) { doc ->
        doc.put("favorites", JSONArray(doc.getJSONArray("favorites").objects().filter { it.optString("id") != id }))
    }

    fun putSettings(email: String, settings: JSONObject) = update(email) { doc ->
        doc.put("settings", cleanSettings(settings)).put("settingsAt", System.currentTimeMillis())
    }

    /**
     * 第一次登入時把瀏覽器裡原有的本機紀錄併進來：進度逐部取較新的、收藏取聯集（雲端的排前面），
     * 設定只在雲端還沒有時才採用本機的。
     */
    fun import(email: String, local: JSONObject) = update(email) { doc ->
        local.optJSONObject("progress")?.let { incoming ->
            for (id in incoming.keySet()) incoming.optJSONObject(id)?.let { cleanProgress(id, it) }?.let { mergeProgress(doc, id, it) }
        }
        local.optJSONArray("favorites")?.let { incoming ->
            val merged = LibraryRules.unionFirst(doc.getJSONArray("favorites").objects(), incoming.objects().mapNotNull(::cleanSeries), MAX_FAVORITES) { it.optString("id") }
            doc.put("favorites", JSONArray(merged))
        }
        if (doc.optLong("settingsAt") == 0L) local.optJSONObject("settings")?.let { doc.put("settings", cleanSettings(it)).put("settingsAt", System.currentTimeMillis()) }
    }

    private fun update(email: String, change: (JSONObject) -> Unit): JSONObject = synchronized(this) {
        val doc = load(email)
        change(doc)
        save(email, doc)
        JSONObject(doc.toString())
    }

    private fun file(email: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(email.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.json")
    }

    private fun load(email: String): JSONObject = cache.getOrPut(email) {
        val doc = runCatching { JSONObject(file(email).readText()) }.getOrDefault(JSONObject())
        if (doc.optJSONArray("favorites") == null) doc.put("favorites", JSONArray())
        if (doc.optJSONObject("progress") == null) doc.put("progress", JSONObject())
        if (doc.optJSONObject("settings") == null) doc.put("settings", JSONObject())
        if (doc.optJSONObject("deleted") == null) doc.put("deleted", JSONObject())
        if (!doc.has("clearedAt")) doc.put("clearedAt", 0)
        doc.put("email", email)
    }

    private fun save(email: String, doc: JSONObject) {
        dir.mkdirs()
        val target = file(email)
        val temp = File(dir, target.name + ".tmp")
        temp.writeText(doc.toString())
        if (!temp.renameTo(target)) { target.delete(); temp.renameTo(target) }
    }

    private fun tombstones(doc: JSONObject) = HistorySync.Tombstones.decode(doc)

    private fun setTombstones(doc: JSONObject, value: HistorySync.Tombstones) {
        doc.put("deleted", JSONObject(value.deleted)).put("clearedAt", value.clearedAt)
    }

    private fun mergeProgress(doc: JSONObject, id: String, entry: JSONObject) {
        // 已經被刪除或清空蓋過的舊進度（例如另一台裝置還沒同步到刪除）不收。
        if (!tombstones(doc).keeps(id, entry.optLong("at"))) return
        val progress = doc.getJSONObject("progress")
        val old = progress.optJSONObject(id)
        val watched = linkedSetOf<Int>()
        old?.optJSONArray("watched")?.let { list -> (0 until list.length()).forEach { watched += list.optInt(it) } }
        entry.optJSONArray("watched")?.let { list -> (0 until list.length()).forEach { watched += list.optInt(it) } }
        val newer = if (LibraryRules.replaces(old?.optLong("at"), entry.optLong("at"))) entry else old!!
        // 網頁送來的條目可能沒有 episodeId：同一集時沿用電視留下的，電視續播才對得上。
        if (newer === entry && entry.optString("episodeId").isEmpty() && old != null && old.optInt("episode") == entry.optInt("episode"))
            old.optString("episodeId").takeIf { it.isNotEmpty() }?.let { entry.put("episodeId", it) }
        newer.put("watched", JSONArray(watched.toList().takeLast(MAX_WATCHED)))
        progress.put(id, newer)
        // 紀錄太多時丟掉最久沒看的。
        if (progress.length() > MAX_PROGRESS) {
            val keep = LibraryRules.mostRecent(progress.keySet(), MAX_PROGRESS) { progress.optJSONObject(it)?.optLong("at") ?: 0 }.toSet()
            progress.keySet().filter { it !in keep }.forEach(progress::remove)
        }
    }

    private fun cleanSeries(series: JSONObject): JSONObject? {
        val id = series.optString("id")
        if (!id.matches(idPattern)) return null
        return JSONObject().put("id", id).put("title", LibraryRules.cleanText(series.optString("title"), 200))
            .put("cover", LibraryRules.cleanCover(series.optString("cover")))
            .put("badge", LibraryRules.cleanText(series.optString("badge"), 50))
    }

    private fun cleanProgress(id: String, entry: JSONObject): JSONObject? {
        if (!id.matches(idPattern)) return null
        val series = entry.optJSONObject("series")?.let(::cleanSeries)?.takeIf { it.optString("id") == id } ?: return null
        val watched = entry.optJSONArray("watched")?.let { list -> (0 until list.length()).map { list.optInt(it, -1) }.filter { it in 0..100_000 } }.orEmpty()
        return JSONObject().put("series", series)
            .put("episode", entry.optInt("episode").coerceIn(0, 100_000))
            .put("time", entry.optDouble("time", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 86_400.0) ?: 0.0)
            .put("duration", entry.optDouble("duration", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 86_400.0) ?: 0.0)
            .put("total", entry.optInt("total").coerceIn(0, 100_000))
            .put("watched", JSONArray(watched.takeLast(MAX_WATCHED)))
            .put("at", entry.optLong("at").coerceIn(0, Long.MAX_VALUE / 2))
            .also { clean ->
                entry.optString("episodeId").takeIf { it.matches(EPISODE_ID) }?.let { clean.put("episodeId", it) }
                if (entry.opt("completed") is Boolean) clean.put("completed", entry.getBoolean("completed"))
            }
    }

    private fun cleanSettings(settings: JSONObject): JSONObject {
        val clean = JSONObject()
        settings.optInt("quality", 0).takeIf { it in listOf(480, 720, 1080) }?.let { clean.put("quality", it) }
        settings.optDouble("rate", 0.0).takeIf { it in 0.25..4.0 }?.let { clean.put("rate", it) }
        settings.optString("danmaku").takeIf { it in listOf("full", "top", "off") }?.let { clean.put("danmaku", it) }
        if (settings.has("autoNext")) clean.put("autoNext", settings.optBoolean("autoNext", true))
        settings.optDouble("volume", -1.0).takeIf { it in 0.0..1.0 }?.let { clean.put("volume", it) }
        return clean
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    companion object {
        /** 區域網路直接連線的共用紀錄（不含 @，不會和 Cloudflare Access 的 email 撞名）。 */
        const val HOME = "home"
        private val EPISODE_ID = Regex("[A-Za-z0-9_-]{1,64}")
        const val MAX_FAVORITES = 2000
        const val MAX_PROGRESS = 2000
        const val MAX_WATCHED = 2000
    }
}
