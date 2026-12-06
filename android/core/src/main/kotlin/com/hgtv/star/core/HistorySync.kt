// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/**
 * 观看历史的家庭同步：电视与网页版共用同一份记录，存在 Mac 上的网页服务（`/api/library`）。
 *
 * 共享格式就是网页版的进度条目（秒、集数下标），电视多带 `episodeId` / `completed` 两个字段：
 * ```
 * { "progress": {"<剧集 ID>": {series,episode,episodeId,time,duration,total,watched,completed,at}},
 *   "deleted": {"<剧集 ID>": 删除时间}, "clearedAt": 清空时间 }
 * ```
 * 合并是「按剧取较新 + 删除墓碑」：一条进度只有在比它的删除时间、清空时间都新时才留下。
 * 重送、乱序都不会出错（同一份输入合并几次结果都一样）。
 *
 * 服务器有两种：家里 Mac 的网页服务（`http://` 区域网路、不验证、每次回整份），
 * 或 Cloudflare Worker（`https://`、Bearer TOKEN、见仓库的 `cloud/`）。Worker 回应带 `rev`，
 * 下次请求带 `since=rev` 只拿之后变动的部分，用户端也只送上次同步之后改过的记录（D1 免费方案按读写列数计）。
 */
object HistorySync {
    const val MAX_TOMBSTONES = 2000
    private val EPISODE_ID = Regex("[A-Za-z0-9_-]{1,64}")

    /** 删除记录：逐部的删除时间 + 一次「全部清空」的时间。 */
    data class Tombstones(val deleted: Map<String, Long> = emptyMap(), val clearedAt: Long = 0) {
        /** 这条进度（更新于 [at]）没有被删除或清空盖掉。 */
        fun keeps(id: String, at: Long) = at > clearedAt && deleted[id].let { it == null || at > it }
        fun delete(id: String, at: Long) = copy(deleted = trim(deleted + (id to maxOf(at, deleted[id] ?: 0))))
        fun clear(at: Long) = copy(clearedAt = maxOf(clearedAt, at))
        fun merge(other: Tombstones): Tombstones {
            val all = HashMap(deleted)
            other.deleted.forEach { (id, at) -> all[id] = maxOf(at, all[id] ?: 0) }
            return Tombstones(trim(all), maxOf(clearedAt, other.clearedAt))
        }
        fun json() = JSONObject().put("deleted", JSONObject(deleted)).put("clearedAt", clearedAt)
        companion object {
            fun decode(o: JSONObject?): Tombstones {
                if (o == null) return Tombstones()
                val deleted = o.optJSONObject("deleted")?.let { map ->
                    map.keySet().filter { LibraryRules.SERIES_ID.matches(it) }.associateWith { map.optLong(it).coerceIn(0, Long.MAX_VALUE / 2) }
                }.orEmpty()
                return Tombstones(trim(deleted), o.optLong("clearedAt").coerceIn(0, Long.MAX_VALUE / 2))
            }
            /** 墓碑太多时丢最早的（那么旧的进度也不太可能再被送回来）。 */
            private fun trim(map: Map<String, Long>) =
                if (map.size <= MAX_TOMBSTONES) map else LibraryRules.mostRecent(map.entries, MAX_TOMBSTONES) { it.value }.associate { it.key to it.value }
        }
    }

    /** 电视的一条进度 → 共享条目。[total] 是总集数（不知道就 0）。 */
    fun entry(p: BackupProgress, total: Int = 0): JSONObject = JSONObject()
        .put("series", JSONObject().put("id", p.series.id).put("title", LibraryRules.cleanText(p.series.title, 200))
            .put("cover", LibraryRules.cleanCover(p.series.cover)).put("badge", LibraryRules.cleanText(p.series.badge, 50)))
        .put("episode", p.episodeIndex).put("episodeId", p.episodeId)
        .put("time", p.position / 1000.0).put("duration", p.duration / 1000.0)
        .put("total", total.coerceAtLeast(0)).put("completed", p.completed).put("at", p.updatedAt)
        .put("watched", org.json.JSONArray(if (p.completed) listOf(p.episodeIndex) else emptyList()))

    /** 共享条目 → 电视进度；格式不对回 null。网页存的条目没有 `completed` 时按「播到最后两秒内」判断。 */
    fun progress(id: String, o: JSONObject): BackupProgress? = runCatching {
        if (!LibraryRules.SERIES_ID.matches(id)) return null
        val s = o.getJSONObject("series")
        if (s.optString("id") != id) return null
        val title = LibraryRules.cleanText(s.optString("title"), 200).ifBlank { return null }
        val series = Series(id, title, LibraryRules.cleanCover(s.optString("cover")), "", LibraryRules.cleanText(s.optString("badge"), 100))
        fun seconds(key: String) = o.optDouble(key, 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 604_800.0) ?: 0.0
        val time = seconds("time"); val duration = seconds("duration")
        val completed = if (o.has("completed")) o.optBoolean("completed") else duration > 0 && time >= duration - 2
        val episodeId = o.optString("episodeId").takeIf { EPISODE_ID.matches(it) }.orEmpty()
        val at = o.optLong("at").takeIf { it > 0 } ?: return null
        BackupProgress(series, episodeId, o.optInt("episode").coerceIn(0, 100_000), (time * 1000).toLong(), (duration * 1000).toLong(), completed, at)
    }.getOrNull()

    /**
     * 合并结果：新的本机历史、合并后的墓碑、历史是否有变化（有变化才需要重画页面），
     * 以及服务器给的增量游标 [rev]（0 = 服务器不支持增量，下次照样整份）。
     */
    data class Merged(val history: List<BackupProgress>, val tombstones: Tombstones, val changed: Boolean, val rev: Long = 0)

    /** 把服务端回来的整份记录并进本机历史。 */
    fun mergeLocal(local: List<BackupProgress>, localTombstones: Tombstones, remote: JSONObject, limit: Int = 200): Merged {
        val tombstones = localTombstones.merge(Tombstones.decode(remote))
        val records = local.associateBy { it.series.id }.toMutableMap()
        remote.optJSONObject("progress")?.let { map ->
            for (id in map.keySet()) {
                val incoming = map.optJSONObject(id)?.let { progress(id, it) } ?: continue
                val prior = records[id]
                if (LibraryRules.replaces(prior?.updatedAt, incoming.updatedAt)) {
                    // 网页端的条目可能没有 episodeId：同一集时沿用本机已知的那个，续播才能对上。
                    records[id] = if (incoming.episodeId.isEmpty() && prior != null && prior.episodeIndex == incoming.episodeIndex) incoming.copy(episodeId = prior.episodeId) else incoming
                }
            }
        }
        val kept = LibraryRules.mostRecent(records.values.filter { tombstones.keeps(it.series.id, it.updatedAt) }, limit) { it.updatedAt }
        val before = LibraryRules.mostRecent(local, limit) { it.updatedAt }
        return Merged(kept, tombstones, kept != before, remote.optLong("rev").coerceAtLeast(0))
    }

    /**
     * 送给服务端的请求体：本机历史 + 墓碑。[totals] 是已知的总集数。
     *
     * [changedAfter] > 0 时只送那之后改过的记录与墓碑（上次同步成功的时间，调用方自己留余量）；
     * [since] 是上次回应的 `rev`，有它服务器只回之后变动的部分。两者都是 0 就是整份交换。
     */
    fun request(local: List<BackupProgress>, tombstones: Tombstones, totals: Map<String, Int> = emptyMap(), since: Long = 0, changedAfter: Long = 0): JSONObject {
        val progress = JSONObject()
        local.filter { it.updatedAt > changedAfter }.forEach { progress.put(it.series.id, entry(it, totals[it.series.id] ?: 0)) }
        val sent = tombstones.copy(deleted = tombstones.deleted.filterValues { it > changedAfter })
        return sent.json().put("progress", progress).also { if (since > 0) it.put("since", since) }
    }

    /**
     * 解析配对连结：`https://hgtv-sync.xxx.workers.dev/#t=TOKEN`（Worker 部署后的网址 + TOKEN），
     * 或单纯的服务器地址。回传（规整后的服务器地址，TOKEN）；地址不合格回 null。
     */
    fun parseLink(raw: String): Pair<String, String>? {
        val text = raw.trim()
        val token = text.substringAfter("#t=", "").let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }.trim()
        val server = normalizeServer(text.substringBefore('#')) ?: return null
        if (token.length > 512 || token.any { it.isISOControl() || it.isWhitespace() }) return null
        return server to token
    }

    /**
     * 同步服务器地址，回传规整后的 `http(s)://host:port`；不合格回 null。
     *
     * - `https://`：Cloudflare Worker 之类的公开服务（要搭配 TOKEN）；
     * - `http://`：只接受区域网路内的地址（私有 IPv4 或 `.local`，默认端口 8686），
     *   因为这条连线不加密（家里的 Mac 没有凭证）；对外网一律不送明文。
     * 没写协议时：像内网地址就当 `http://`，否则当 `https://`。
     */
    fun normalizeServer(raw: String): String? = runCatching {
        val trimmed = raw.trim().removeSuffix("/")
        val text = if (trimmed.contains("://")) trimmed else if (privateHost(trimmed.substringBefore(':').lowercase())) "http://$trimmed" else "https://$trimmed"
        val uri = URI(text)
        val host = uri.host?.lowercase() ?: return null
        if (uri.userInfo != null || (uri.path ?: "").isNotEmpty() || uri.query != null || uri.fragment != null) return null
        when (uri.scheme) {
            "http" -> {
                if (!privateHost(host)) return null
                val port = if (uri.port == -1) 8686 else uri.port
                if (port !in 1..65535) return null
                "http://$host:$port"
            }
            "https" -> {
                if (!host.contains('.') || host == "localhost" || !host.matches(Regex("[a-z0-9.-]+"))) return null
                if (uri.port == -1 || uri.port == 443) "https://$host" else if (uri.port in 1..65535) "https://$host:${uri.port}" else null
            }
            else -> null
        }
    }.getOrNull()

    /** 是不是 Cloudflare 这类要 TOKEN 的公开服务器（`https://`）。 */
    fun isCloud(server: String) = server.startsWith("https://")

    private fun privateHost(host: String): Boolean {
        if (host.endsWith(".local") && host.length > 6) return host.matches(Regex("[a-z0-9.-]+"))
        val parts = host.split('.').map { it.toIntOrNull() ?: return false }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return false
        return parts[0] == 10 || (parts[0] == 172 && parts[1] in 16..31) || (parts[0] == 192 && parts[1] == 168)
    }

    private val https by lazy {
        okhttp3.OkHttpClient.Builder().connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS).callTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    /**
     * 对 [server]（[normalizeServer] 的产物）发 `POST /api/library/sync`，回传服务端的记录。
     *
     * `https://` 走 OkHttp 并带 `Authorization: Bearer [token]`。
     * 区域网路的 `http://` 直接用 Socket 写 HTTP/1.1：应用的网络安全配置只对平台的 CDN 放行明文，
     * 区域网路的地址又是用户自己填的、编译时不知道，没法写进配置。这里只连内网地址（见 [normalizeServer]）。
     */
    fun post(server: String, body: JSONObject, token: String = "", timeoutMs: Int = 8000): JSONObject {
        if (isCloud(server)) {
            val request = okhttp3.Request.Builder().url("$server/api/library/sync")
                .header("Authorization", "Bearer $token")
                .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            https.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (response.code != 200) error(runCatching { JSONObject(text).optString("error") }.getOrNull()?.ifBlank { null } ?: "同步伺服器回應 ${response.code}")
                return JSONObject(text)
            }
        }
        val uri = URI(server)
        val payload = body.toString().toByteArray(Charsets.UTF_8)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(uri.host, uri.port), timeoutMs)
            socket.soTimeout = timeoutMs
            val head = "POST /api/library/sync HTTP/1.1\r\nHost: ${uri.host}:${uri.port}\r\nContent-Type: application/json\r\n" +
                "Content-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply { write(head.toByteArray(Charsets.US_ASCII)); write(payload); flush() }
            val input = socket.getInputStream().buffered()
            val status = line(input).split(' ').getOrNull(1)?.toIntOrNull() ?: error("同步伺服器回應無效")
            val headers = generateSequence { line(input).takeIf { it.isNotEmpty() } }
                .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            val bytes = when {
                headers["transfer-encoding"]?.contains("chunked", true) == true -> chunked(input)
                headers["content-length"] != null -> read(input, headers.getValue("content-length").toInt().also { require(it in 0..MAX_RESPONSE) })
                else -> read(input, MAX_RESPONSE, exact = false)
            }
            val text = bytes.toString(Charsets.UTF_8)
            if (status != 200) error(runCatching { JSONObject(text).optString("error") }.getOrNull()?.ifBlank { null } ?: "同步伺服器回應 $status")
            return JSONObject(text)
        }
    }

    private const val MAX_RESPONSE = 8 * 1024 * 1024

    private fun line(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1 || b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
            require(out.size() < 16 * 1024) { "同步伺服器回應無效" }
        }
        return String(out.toByteArray(), Charsets.US_ASCII)
    }

    /**
     * 读 [count] 个字节（[exact]=false 时读到结尾或上限为止）。
     * 不用 `InputStream.readNBytes`：电视（Android 11）没有它，API 33 才加。
     */
    private fun read(input: InputStream, count: Int, exact: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < count) {
            val n = input.read(buffer, 0, minOf(buffer.size, count - out.size()))
            if (n == -1) { require(!exact) { "同步伺服器回應不完整" }; break }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun chunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val size = line(input).substringBefore(';').trim().toInt(16)
            if (size == 0) break
            require(out.size() + size <= MAX_RESPONSE) { "同步資料太大" }
            out.write(read(input, size)); line(input)
        }
        return out.toByteArray()
    }
}
