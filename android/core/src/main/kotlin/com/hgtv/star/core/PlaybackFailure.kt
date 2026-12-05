// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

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
enum class FailureKind(val label: String, val code: String) {
    CODEC("片源格式", "NO_TV_CODEC"),
    EMPTY("播放介面", "EMPTY_RESPONSE"),
    REGISTER("裝置註冊", "DEVICE_REGISTER"),
    EXPIRED("片源連結", "URL_EXPIRED"),
    NETWORK("網路", "NETWORK"),
    DECODE("解碼", "DECODE"),
    UNKNOWN("播放", "UNKNOWN"),
}

data class FailureInfo(
    val kind: FailureKind,
    val headline: String,
    val detail: String,
    /** 自动重试有意义（网络抖动、接口偶发）才为真；片源格式这种重试多少次都一样。 */
    val retryable: Boolean,
    /** 「尝试 720P」这个按钮有没有意义：只有解码与网络类问题降清晰度可能有帮助。 */
    val offerLowerQuality: Boolean,
) {
    /** 网页版 `/api/failure` 的回应：前端照这几个字段画出与电视同一张错误卡。 */
    fun toJson(): org.json.JSONObject = org.json.JSONObject()
        .put("kind", kind.name).put("label", kind.label).put("code", kind.code)
        .put("headline", headline).put("detail", detail)
        .put("retryable", retryable).put("offerLowerQuality", offerLowerQuality)
}

object PlaybackFailure {
    /**
     * [errorCode] 是 media3 `PlaybackException.errorCode`（不是播放器异常时传 null）。
     * 2000..2999 是 IO / 网络，3000..4999 是解析与解码（见 media3 文档）。
     */
    fun classify(problem: Throwable, errorCode: Int? = null): FailureInfo {
        val chain = generateSequence(problem) { it.cause }.take(8).toList()
        val text = chain.joinToString("\n") { it.message.orEmpty() }
        fun has(vararg words: String) = words.any { text.contains(it) }
        return when {
            has("沒有電視可播放的畫質", "沒有可解碼的影片軌道") -> FailureInfo(
                FailureKind.CODEC, "這一集只有電視解不了的片源格式",
                "平台只給了電視硬體解碼器不支援的編碼，換畫質也沒有用。可以先看其他集，稍後再回來。",
                retryable = false, offerLowerQuality = false,
            )
            has("空回應", "播放介面暫不可用") -> FailureInfo(
                FailureKind.EMPTY, "平台暫時沒有回傳播放資訊",
                "通常是平台調整了介面，所有劇集都會受影響。已經自動重試，稍後再試或檢查 app 更新。",
                retryable = true, offerLowerQuality = false,
            )
            has("裝置尚未註冊", "裝置註冊") -> FailureInfo(
                FailureKind.REGISTER, "播放裝置註冊失敗",
                "電視還沒拿到平台認可的裝置身分。請檢查網路與 DNS（廣告過濾可能攔截註冊網域）後重試。",
                retryable = true, offerLowerQuality = false,
            )
            Regex("HTTP (403|404|410)").containsMatchIn(text) || has("影片資源已變化") -> FailureInfo(
                FailureKind.EXPIRED, "影片連結已過期",
                "暫停太久後連結會失效，重新取得即可，觀看進度會保留。",
                retryable = true, offerLowerQuality = false,
            )
            chain.any { it is SocketTimeoutException || it is UnknownHostException || it is ConnectException || it is SSLException } ||
                errorCode in 2000..2999 || has("timeout", "逾時") -> FailureInfo(
                FailureKind.NETWORK, "連線影片伺服器失敗",
                "電視的網路可能不穩定，恢復後會從原來的位置繼續播放。",
                retryable = true, offerLowerQuality = true,
            )
            errorCode in 3000..4999 -> FailureInfo(
                FailureKind.DECODE, "電視無法解碼目前影片",
                "可以嘗試更低的畫質，或換一集。",
                retryable = false, offerLowerQuality = true,
            )
            else -> FailureInfo(
                FailureKind.UNKNOWN, "播放失敗",
                "可以重試或切換畫質，觀看進度會保留。",
                retryable = problem is IOException, offerLowerQuality = true,
            )
        }
    }
}
