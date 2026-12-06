// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star

import android.util.Log
import com.hgtv.star.core.HistorySync
import com.hgtv.star.list.showCatalog

/**
 * 电视与网页版共用观看记录：把本机历史和同步服务器（`POST /api/library/sync`）的那份双向合并。
 * 服务器可以是家里 Mac 的网页服务（区域网路），也可以是 Cloudflare Worker（`https://` + TOKEN，见仓库 `cloud/`）。
 *
 * 什么时候同步：
 * - 进应用 / 回到前台立刻同步一次；停在列表页时每分钟再拉一次（网页上刚看的会出现在首页）；
 * - 播放中进度每 5 秒落盘一次，这里节流成最多 30 秒推一次；暂停、退出播放时立刻推；
 * - 删除、清空记录后马上推（带删除时间，服务器与其他装置照着删）。
 *
 * 没设定服务器地址时什么都不做。同一时间只有一个请求在跑，期间再要求同步就等它回来再补一次。
 * 合并规则在 core 的 [HistorySync]，与网页服务端同一套。
 */
internal class HistorySyncer(private val activity: MainActivity) {
    private companion object {
        const val PUSH_DELAY = 30_000L
        const val POLL_INTERVAL = 60_000L
    }
    private var running = false
    private var again = false
    private var scheduledAt = 0L
    /** 已知的总集数（只在内存里，用于网页显示「共 N 集」）。 */
    private val totals = HashMap<String, Int>()
    /** 最近一次结果，设置页显示用。 */
    var status = "尚未同步"; private set
    private val runnable = Runnable { scheduledAt = 0; start() }

    val enabled get() = HistorySync.normalizeServer(activity.library.syncServer) != null

    fun total(id: String, count: Int) { if (count > 0) totals[id] = count }

    /** [delayMs] 之后同步；已经排了更早的就沿用那一次（节流，不是每次往后推）。 */
    fun schedule(delayMs: Long = PUSH_DELAY) {
        if (!enabled) return
        val at = android.os.SystemClock.uptimeMillis() + delayMs
        if (scheduledAt != 0L && scheduledAt <= at) return
        activity.main.removeCallbacks(runnable)
        scheduledAt = at
        activity.main.postAtTime(runnable, at)
    }

    fun now() = schedule(0)

    fun stop() { activity.main.removeCallbacks(runnable); scheduledAt = 0 }

    private fun start() {
        val library = activity.library
        if (activity.isDestroyed || !library.isLoaded) return
        val server = HistorySync.normalizeServer(library.syncServer) ?: return
        if (running) { again = true; return }
        running = true
        val token = library.syncToken
        // 增量：只送上次成功之后改过的（留一分钟余量），服务器也只回 rev 之后的变动。
        val (rev, pushedAt) = library.syncCursor(server)
        val startedAt = System.currentTimeMillis()
        val body = HistorySync.request(library.history(), library.tombstones(), totals, since = rev,
            changedAfter = if (pushedAt > 0) pushedAt - 60_000 else 0)
        val submitted = runCatching {
            activity.io.submit {
                val result = runCatching { HistorySync.post(server, body, token) }
                activity.main.post { finish(result, server, startedAt) }
            }
        }
        if (submitted.isFailure) running = false
    }

    private fun finish(result: Result<org.json.JSONObject>, server: String, startedAt: Long) {
        running = false
        if (activity.isDestroyed) return
        val library = activity.library
        result.onSuccess { remote ->
            // 合并用的是「现在」的本机历史：请求在路上时又存的进度不会被盖掉。
            val merged = HistorySync.mergeLocal(library.history(), library.tombstones(), remote)
            library.applySync(merged)
            // 送出期间服务器地址被改掉的话，这份游标不属于新地址，不存。
            if (library.syncServer == server) library.saveSyncCursor(server, merged.rev, startedAt)
            status = "已同步 · " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
            if (merged.changed) refreshVisible()
        }.onFailure { problem ->
            status = "同步失敗：${problem.message ?: "無法連線"}"
            Log.i("HGTV", "History sync failed: ${problem.message}")
        }
        if (again) { again = false; start() }
        else if (activity.foreground && activity.screen == "catalog") schedule(POLL_INTERVAL)
    }

    /** 首页（历史剧架）或历史集合页正显示着：重建一次，让别的装置看过的剧出现。 */
    private fun refreshVisible() {
        with(activity) {
            if (!foreground || screen != "catalog" || tvTools.showing) return
            if ((tab == TAB_HOME && collection == null) || collection == "history") showCatalog()
        }
    }
}
