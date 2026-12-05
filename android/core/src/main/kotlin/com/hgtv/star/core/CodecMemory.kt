// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

import org.json.JSONObject

/**
 * 一次成功播放用的「取得方式」：哪一条播放路由（[ContentRepository] 的路由名）给的模型、选了哪种编码。
 * 编码是平台的 `codec_type`（`bytevc1`、`h264`…，小写）；旧形态没标编码时为空字串。
 */
data class PlaybackMethod(val route: String, val codec: String)

/** 一段文字的落盘位置：电视用 SharedPreferences，网页版用文件。 */
interface TextStorage {
    fun read(): String?
    fun write(value: String)
}

/**
 * 记住每个系列上次**真的放出画面**的取得方式，下次同系列先用它。
 *
 * 平台按身份、按剧给的编码与能用的路由都不一样（2026-12-05 起有的身份只拿得到 bytevc2），
 * 每集都从头轮一遍路由、挑到电视解不了的编码再失败重来，起播会很慢。
 * 键是 [SeriesSeasons.normalize]（剥季号、统一标点），所以**同一部剧的不同季共用一笔**。
 *
 * 最多保留 [limit] 个系列，最久没用到的先丢。只存路由名与编码，不存网址、身份或剧名原文以外的东西。
 */
class CodecMemory(private val storage: TextStorage, private val limit: Int = 300) {
    private val entries = object : LinkedHashMap<String, PlaybackMethod>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PlaybackMethod>?) = size > limit
    }

    init {
        runCatching {
            val json = JSONObject(storage.read().orEmpty().ifBlank { "{}" })
            for (key in json.keySet()) json.optJSONObject(key)?.let { row ->
                val route = row.optString("route")
                if (route.isNotBlank()) entries[key] = PlaybackMethod(route, row.optString("codec"))
            }
        }
    }

    /** 这个系列上次成功的方式；没记过是 null。 */
    @Synchronized fun get(title: String): PlaybackMethod? = key(title)?.let(entries::get)

    /** 记下成功的方式（路由为空的不记：那是预取或旧接口，说明不了什么）。 */
    @Synchronized fun record(title: String, method: PlaybackMethod) {
        val key = key(title) ?: return
        if (method.route.isBlank() || entries[key] == method) return
        entries[key] = method
        storage.write(JSONObject().apply {
            entries.forEach { (k, m) -> put(k, JSONObject().put("route", m.route).put("codec", m.codec)) }
        }.toString())
    }

    /** 记过的方式这次解不了：忘掉，免得下次又先试它。 */
    @Synchronized fun forget(title: String) {
        val key = key(title) ?: return
        if (entries.remove(key) != null) storage.write(JSONObject().apply {
            entries.forEach { (k, m) -> put(k, JSONObject().put("route", m.route).put("codec", m.codec)) }
        }.toString())
    }

    private fun key(title: String) = SeriesSeasons.normalize(title).takeIf { it.isNotEmpty() }
}
