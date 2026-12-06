// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.web

import com.hgtv.star.core.HistorySync
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 把家裡共用的觀看紀錄（[UserLibrary.HOME]）同步到 Cloudflare Worker（倉庫的 `cloud/`）。
 *
 * Mac 在這裡只是另一台「同步裝置」：瀏覽器照常連 Mac，Mac 在背景和雲端交換，TOKEN 只放在 Mac 上。
 * 電視若直接連雲端，Mac 關機時也能同步；開機後這裡會把兩邊補齊。
 *
 * - 每分鐘拉一次（帶 `since` 只拿變動的部分）；本機有寫入時 3 秒後推一次。
 * - 只送有變動的劇（[poke] 記下的 ID），不按時間挑：瀏覽器的時鐘可能和 Mac 差很多。
 *   服務剛啟動時那批 ID 不在記憶體裡，所以第一次整份推送。
 * - 合併規則與電視相同（core 的 [HistorySync]），回來的資料用 [UserLibrary.sync] 併進本機。
 */
class CloudSync(private val library: UserLibrary, private val server: String, private val token: String, private val stateFile: File) {
    private val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "hgtv-cloud-sync").apply { isDaemon = true } }
    private val dirty = HashSet<String>()
    private var full = true
    private var pending: ScheduledFuture<*>? = null
    /** 最近一次結果，`/api/me` 顯示用。 */
    @Volatile var status: JSONObject = JSONObject().put("ok", false).put("message", "尚未同步"); private set

    fun start() { executor.scheduleWithFixedDelay({ run() }, 2, 60, TimeUnit.SECONDS) }

    /** 本機紀錄有變：記下哪幾部（空的也行，例如清空），3 秒後推一次（連續寫入合併成一次）。 */
    fun poke(ids: Collection<String> = emptyList()) = synchronized(this) {
        dirty += ids
        if (pending?.isDone == false) return@synchronized
        pending = executor.schedule({ run() }, 3, TimeUnit.SECONDS)
    }

    private fun run() {
        val (ids, everything) = synchronized(this) { (dirty.toSet() to full).also { dirty.clear() } }
        val startedAt = System.currentTimeMillis()
        try {
            val state = runCatching { JSONObject(stateFile.readText()) }.getOrNull()?.takeIf { it.optString("server") == server }
            val doc = library.get(UserLibrary.HOME)
            val progress = doc.getJSONObject("progress")
            val deleted = doc.optJSONObject("deleted") ?: JSONObject()
            val body = JSONObject().put("clearedAt", doc.optLong("clearedAt"))
                .put("progress", JSONObject().also { out -> progress.keySet().filter { everything || it in ids }.forEach { out.put(it, progress.get(it)) } })
                .put("deleted", JSONObject().also { out -> deleted.keySet().filter { everything || it in ids }.forEach { out.put(it, deleted.get(it)) } })
            state?.optLong("rev")?.takeIf { it > 0 }?.let { body.put("since", it) }
            val reply = HistorySync.post(server, body, token, 20_000)
            library.sync(UserLibrary.HOME, reply)
            synchronized(this) { full = false }
            reply.optLong("rev").takeIf { it > 0 }?.let { rev ->
                runCatching { stateFile.parentFile?.mkdirs(); stateFile.writeText(JSONObject().put("server", server).put("rev", rev).toString()) }
            }
            status = JSONObject().put("ok", true).put("at", startedAt)
        } catch (problem: Exception) {
            // 失敗：這批 ID 放回去，下一輪再送。
            synchronized(this) { dirty += ids }
            status = JSONObject().put("ok", false).put("at", startedAt).put("message", problem.message ?: "無法連線")
            System.err.println("雲端同步失敗：${problem.message}")
        }
    }

    companion object {
        /**
         * 讀設定：`--cloud-link` 參數、環境變數 `HGTV_CLOUD_LINK`，或資料夾裡的 `cloud.json`（`{"link": "…"}`）。
         * 連結就是 Worker 的配對連結 `https://…workers.dev/#t=TOKEN`。沒設定回 null。
         */
        fun configure(library: UserLibrary, dataDir: File, link: String?): CloudSync? {
            val raw = link?.takeIf { it.isNotBlank() }
                ?: runCatching { JSONObject(File(dataDir, "cloud.json").readText()).optString("link") }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: return null
            val (server, token) = HistorySync.parseLink(raw)?.takeIf { HistorySync.isCloud(it.first) && it.second.isNotEmpty() }
                ?: run { System.err.println("雲端同步設定無效：要是 https://…/#t=TOKEN"); return null }
            return CloudSync(library, server, token, File(dataDir, "cloud-state.json"))
        }
    }
}
