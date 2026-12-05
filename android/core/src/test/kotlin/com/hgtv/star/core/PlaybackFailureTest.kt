// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackFailureTest {
    @Test fun bytevc2OnlyIsACodecProblemWithoutRetryOrLowerQuality() {
        val info = PlaybackFailure.classify(IOException("沒有電視可播放的畫質，請稍後再試或選擇其他劇集"))
        assertEquals(FailureKind.CODEC, info.kind)
        assertFalse(info.retryable)
        assertFalse(info.offerLowerQuality)
    }

    @Test fun emptyPlaybackResponseIsAnInterfaceProblem() {
        assertEquals(FailureKind.EMPTY, PlaybackFailure.classify(IOException("播放介面暫不可用（空回應）")).kind)
    }

    @Test fun causeChainIsSearched() {
        val wrapped = RuntimeException("outer", IOException("播放裝置尚未註冊"))
        assertEquals(FailureKind.REGISTER, PlaybackFailure.classify(wrapped).kind)
    }

    @Test fun forbiddenRangeRequestMeansTheLinkExpired() {
        assertEquals(FailureKind.EXPIRED, PlaybackFailure.classify(IOException("影片伺服器不支援分段讀取（HTTP 403）")).kind)
    }

    @Test fun timeoutsAndIoErrorCodesAreNetwork() {
        assertEquals(FailureKind.NETWORK, PlaybackFailure.classify(SocketTimeoutException("timeout")).kind)
        assertEquals(FailureKind.NETWORK, PlaybackFailure.classify(RuntimeException("x"), errorCode = 2001).kind)
    }

    @Test fun decoderErrorsOfferLowerQualityButNoAutoRetry() {
        val info = PlaybackFailure.classify(RuntimeException("decoder"), errorCode = 4003)
        assertEquals(FailureKind.DECODE, info.kind)
        assertTrue(info.offerLowerQuality)
        assertFalse(info.retryable)
    }

    @Test fun jsonCarriesWhatTheWebErrorCardNeeds() {
        val json = PlaybackFailure.classify(IOException("沒有電視可播放的畫質")).toJson()
        assertEquals("CODEC", json.getString("kind"))
        assertEquals("NO_TV_CODEC", json.getString("code"))
        assertFalse(json.getBoolean("retryable"))
        assertTrue(json.getString("headline").isNotBlank())
        assertTrue(json.has("detail") && json.has("label") && json.has("offerLowerQuality"))
    }
}
