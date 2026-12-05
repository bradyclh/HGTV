// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

import java.net.URI

/**
 * 本机记录（收藏 / 观看进度）的合并与清理规则，电视（手机备份合并）与网页版（多装置同步）共用。
 *
 * 两边的数据形状不同（电视是 [BackupProgress]，网页是浏览器送来的 JSON），所以这里只放**规则**：
 * 哪份记录算较新、收藏怎么联集、超过上限丢哪些、外来文字与封面网址怎么清理。改规则只改这里。
 */
object LibraryRules {
    /** 剧集 ID：平台的十进制数字。 */
    val SERIES_ID = Regex("[0-9]{1,30}")

    /** 同一部剧的两份记录：只有**严格较新**的那份才替换现有的（时间相同保留现有，避免来回覆盖）。 */
    fun replaces(existingAt: Long?, incomingAt: Long): Boolean = existingAt == null || incomingAt > existingAt

    /** 收藏联集：[primary] 排前面（已有的、刚收藏的），去重后取前 [limit] 部。 */
    fun <T> unionFirst(primary: List<T>, extra: List<T>, limit: Int, key: (T) -> String): List<T> =
        (primary + extra).distinctBy(key).take(limit)

    /** 记录太多时只留最近的 [limit] 笔（按 [at] 由新到旧）。 */
    fun <T> mostRecent(items: Collection<T>, limit: Int, at: (T) -> Long): List<T> =
        items.sortedByDescending(at).take(limit)

    /** 外来文字：控制字元换成空白，截到 [max] 个字。 */
    fun cleanText(value: String, max: Int): String =
        value.map { if (it.isISOControl()) ' ' else it }.joinToString("").take(max)

    /**
     * 外来封面网址：只收公开的 https 网址（挡掉 localhost、IP、内网域名、带帐密的网址），
     * 否则回空字串。封面会被电视与浏览器直接载入，不能让一份备份或同步资料把它指向内网。
     */
    fun cleanCover(value: String): String = runCatching {
        val uri = URI(value); val host = uri.host.orEmpty().lowercase()
        value.takeIf {
            it.length <= 2048 && uri.scheme == "https" && uri.userInfo == null && host.isNotEmpty() && !host.contains(':') &&
                !host.matches(Regex("[0-9.]+")) && host != "localhost" && !host.endsWith(".local") && !host.endsWith(".lan") &&
                value.none(Char::isISOControl)
        }.orEmpty()
    }.getOrDefault("")
}
