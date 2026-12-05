// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.player

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 播放失败的分类与给用户看的说明。
 *
 * 以前所有错误都显示同一句「播放失败，可重试或切换清晰度。」，
 * 平台改版时只能去 logcat 才看得出是取源、片源格式还是网络出的错。
 * 这里把错误链（[Throwable.cause] 一路往下）归成几类，每类给一句白话标题、一段说明、
 * 一个短错误码，以及「该给哪些按钮」的提示：片源格式问题换清晰度没用，就不给「尝试 720P」。
 *
 * 只看异常类型与本地化讯息，**不**依赖 media3：[errorCode] 由调用方从 `PlaybackException` 取出传进来，
 * 因此可以在 JVM 单元测试里直接跑。
 */
internal enum class FailureKind(val label: String, val code: String) {
    CODEC("片源格式", "NO_TV_CODEC"),
    EMPTY("播放接口", "EMPTY_RESPONSE"),
    REGISTER("设备注册", "DEVICE_REGISTER"),
    EXPIRED("片源链接", "URL_EXPIRED"),
    NETWORK("网络", "NETWORK"),
    DECODE("解码", "DECODE"),
    UNKNOWN("播放", "UNKNOWN"),
}

internal data class FailureInfo(
    val kind: FailureKind,
    val headline: String,
    val detail: String,
    /** 自动重试有意义（网络抖动、接口偶发）才为真；片源格式这种重试多少次都一样。 */
    val retryable: Boolean,
    /** 「尝试 720P」这个按钮有没有意义：只有解码与网络类问题降清晰度可能有帮助。 */
    val offerLowerQuality: Boolean,
)

internal object PlaybackFailure {
    /**
     * [errorCode] 是 media3 `PlaybackException.errorCode`（不是播放器异常时传 null）。
     * 2000..2999 是 IO / 网络，3000..4999 是解析与解码（见 media3 文档）。
     */
    fun classify(problem: Throwable, errorCode: Int? = null): FailureInfo {
        val chain = generateSequence(problem) { it.cause }.take(8).toList()
        val text = chain.joinToString("\n") { it.message.orEmpty() }
        fun has(vararg words: String) = words.any { text.contains(it) }
        return when {
            has("没有电视可播放的清晰度", "没有可解码的视频轨道") -> FailureInfo(
                FailureKind.CODEC, "这一集只有电视解不了的片源格式",
                "平台只给了电视硬件解码器不支持的编码，换清晰度也没有用。可以先看其他集，稍后再回来。",
                retryable = false, offerLowerQuality = false,
            )
            has("空响应", "播放接口暂不可用") -> FailureInfo(
                FailureKind.EMPTY, "平台暂时没有返回播放信息",
                "通常是平台调整了接口，所有剧集都会受影响。已经自动重试，稍后再试或检查 app 更新。",
                retryable = true, offerLowerQuality = false,
            )
            has("设备尚未注册", "设备注册") -> FailureInfo(
                FailureKind.REGISTER, "播放设备注册失败",
                "电视还没拿到平台认可的设备身份。请检查网络与 DNS（广告过滤可能拦截注册域名）后重试。",
                retryable = true, offerLowerQuality = false,
            )
            Regex("HTTP (403|404|410)").containsMatchIn(text) || has("视频资源已变化") -> FailureInfo(
                FailureKind.EXPIRED, "视频链接已过期",
                "暂停太久后链接会失效，重新获取即可，观看进度会保留。",
                retryable = true, offerLowerQuality = false,
            )
            chain.any { it is SocketTimeoutException || it is UnknownHostException || it is ConnectException || it is SSLException } ||
                errorCode in 2000..2999 || has("timeout", "超时") -> FailureInfo(
                FailureKind.NETWORK, "连接视频服务器失败",
                "电视的网络可能不稳定，恢复后会从原来的位置继续播放。",
                retryable = true, offerLowerQuality = true,
            )
            errorCode in 3000..4999 -> FailureInfo(
                FailureKind.DECODE, "电视无法解码当前视频",
                "可以尝试更低的清晰度，或换一集。",
                retryable = false, offerLowerQuality = true,
            )
            else -> FailureInfo(
                FailureKind.UNKNOWN, "播放失败",
                "可以重试或切换清晰度，观看进度会保留。",
                retryable = problem is IOException, offerLowerQuality = true,
            )
        }
    }
}
