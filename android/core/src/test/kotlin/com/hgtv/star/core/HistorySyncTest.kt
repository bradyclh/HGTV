// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class HistorySyncTest {
    private fun series(id: String) = Series(id, "劇 $id", "https://img.example.com/$id.jpg", "", "全10集")
    private fun tv(id: String, index: Int, at: Long, completed: Boolean = false, episodeId: String = "v$index") =
        BackupProgress(series(id), episodeId, index, 12_500, 60_000, completed, at)

    @Test fun entryRoundTripsBetweenTvAndShared() {
        val original = tv("1", 3, 1000, completed = true)
        assertEquals(original, HistorySync.progress("1", HistorySync.entry(original, 10)))
    }

    @Test fun webEntryWithoutEpisodeIdOrCompletedIsAccepted() {
        val web = JSONObject().put("series", JSONObject().put("id", "5").put("title", "網頁劇").put("cover", "").put("badge", ""))
            .put("episode", 4).put("time", 59.0).put("duration", 60.0).put("at", 500)
        val p = HistorySync.progress("5", web)!!
        assertEquals("", p.episodeId); assertEquals(4, p.episodeIndex); assertEquals(59_000, p.position); assertTrue(p.completed)
        assertNull(HistorySync.progress("6", web))  // ID 對不上
    }

    @Test fun tombstonesBlockOlderRecordsOnly() {
        val t = HistorySync.Tombstones().delete("1", 100).clear(50)
        assertFalse(t.keeps("1", 100)); assertTrue(t.keeps("1", 101))
        assertFalse(t.keeps("2", 50)); assertTrue(t.keeps("2", 51))
        assertEquals(t, HistorySync.Tombstones.decode(t.json()))
    }

    @Test fun mergeTakesNewerRemoteAppliesDeletesAndKeepsEpisodeId() {
        val local = listOf(tv("1", 2, 100), tv("2", 1, 100), tv("3", 5, 900))
        val remote = JSONObject().put("deleted", JSONObject().put("2", 200)).put("progress", JSONObject()
            .put("1", HistorySync.entry(tv("1", 2, 300)).put("episodeId", "").put("time", 30.0))  // 網頁：同一集、較新
            .put("3", HistorySync.entry(tv("3", 1, 100)))                                        // 較舊，不換
            .put("4", HistorySync.entry(tv("4", 0, 400))))                                       // 新的劇
        val merged = HistorySync.mergeLocal(local, HistorySync.Tombstones(), remote)
        val byId = merged.history.associateBy { it.series.id }
        assertTrue(merged.changed)
        assertEquals(setOf("1", "3", "4"), byId.keys)
        assertEquals("v2", byId.getValue("1").episodeId); assertEquals(30_000, byId.getValue("1").position)
        assertEquals(5, byId.getValue("3").episodeIndex)
        assertEquals(200L, merged.tombstones.deleted["2"])
        assertEquals(listOf("3", "4", "1"), merged.history.map { it.series.id })
        // 再合併一次同樣的資料：沒有變化（冪等）。
        assertFalse(HistorySync.mergeLocal(merged.history, merged.tombstones, remote).changed)
    }

    @Test fun localTombstoneDropsRemoteCopy() {
        val remote = JSONObject().put("progress", JSONObject().put("1", HistorySync.entry(tv("1", 2, 100))))
        val merged = HistorySync.mergeLocal(emptyList(), HistorySync.Tombstones().delete("1", 150), remote)
        assertTrue(merged.history.isEmpty()); assertFalse(merged.changed)
    }

    @Test fun serverMustBeLanAddress() {
        assertEquals("http://192.168.1.170:8686", HistorySync.normalizeServer("192.168.1.170:8686"))
        assertEquals("http://192.168.1.170:8686", HistorySync.normalizeServer(" http://192.168.1.170 "))
        assertEquals("http://10.0.0.2:80", HistorySync.normalizeServer("10.0.0.2:80/"))
        assertEquals("http://mac.local:8686", HistorySync.normalizeServer("Mac.local:8686"))
        assertNull(HistorySync.normalizeServer("http://8.8.8.8:8686"))   // 明碼只給內網
        assertNull(HistorySync.normalizeServer("http://example.com"))
        assertEquals("https://hgtv-sync.me.workers.dev", HistorySync.normalizeServer("hgtv-sync.me.workers.dev/"))
        assertEquals("https://h.example.com:8443", HistorySync.normalizeServer("https://h.example.com:8443"))
        assertNull(HistorySync.normalizeServer("https://localhost"))
        assertNull(HistorySync.normalizeServer("ftp://192.168.1.2"))
        assertNull(HistorySync.normalizeServer("192.168.1.2:8686/api"))
        assertNull(HistorySync.normalizeServer("user@192.168.1.2"))
        assertNull(HistorySync.normalizeServer(""))
    }

    @Test fun pairingLinkCarriesServerAndToken() {
        assertEquals("https://hgtv-sync.me.workers.dev" to "ab+c", HistorySync.parseLink(" https://hgtv-sync.me.workers.dev/#t=ab%2Bc "))
        assertEquals("http://192.168.1.170:8686" to "", HistorySync.parseLink("192.168.1.170:8686"))
        assertNull(HistorySync.parseLink("http://8.8.8.8/#t=x"))
    }

    @Test fun incrementalRequestOnlySendsRecentChanges() {
        val t = HistorySync.Tombstones().delete("8", 50).delete("9", 500)
        val body = HistorySync.request(listOf(tv("1", 1, 100), tv("2", 1, 600)), t, since = 999, changedAfter = 200)
        assertEquals(setOf("2"), body.getJSONObject("progress").keySet())
        assertEquals(setOf("9"), body.getJSONObject("deleted").keySet())
        assertEquals(999L, body.getLong("since"))
        assertFalse(HistorySync.request(emptyList(), t).has("since"))
    }

    @Test fun postTalksToRealHttpServer() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var received: JSONObject? = null
        server.createContext("/api/library/sync") { exchange ->
            received = JSONObject(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            val bytes = JSONObject().put("progress", JSONObject()).put("ok", "中文").toString().toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val reply = HistorySync.post("http://127.0.0.1:${server.address.port}", HistorySync.request(listOf(tv("1", 2, 100)), HistorySync.Tombstones()))
            assertEquals("中文", reply.getString("ok"))
            assertTrue(received!!.getJSONObject("progress").has("1"))
        } finally { server.stop(0) }
    }

    @Test fun resumeFallsBackToIndexWhenEpisodeIdMissing() {
        val episodes = listOf("a", "b", "c")
        assertEquals(1, ResumePlayback.episodeAt(episodes, "", 1))
        assertEquals(2, ResumePlayback.episodeAt(episodes, "c", 0))
        assertEquals(-1, ResumePlayback.episodeAt(episodes, "zzz", 1))  // 有 ID 但對不上：不亂猜
        assertEquals(ResumeTarget(2, 0), ResumePlayback.target(episodes, "", 0, true, 1))
    }
}
