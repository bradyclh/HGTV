// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.player

import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackFailureTest {
    @Test fun bytevc2OnlyIsACodecProblemWithoutRetryOrLowerQuality() {
        val info = PlaybackFailure.classify(IOException("没有电视可播放的清晰度，请稍后再试或选择其他剧集"))
        assertEquals(FailureKind.CODEC, info.kind)
        assertFalse(info.retryable)
        assertFalse(info.offerLowerQuality)
    }

    @Test fun emptyPlaybackResponseIsAnInterfaceProblem() {
        assertEquals(FailureKind.EMPTY, PlaybackFailure.classify(IOException("播放接口暂不可用（空响应）")).kind)
    }

    @Test fun causeChainIsSearched() {
        val wrapped = RuntimeException("outer", IOException("播放设备尚未注册"))
        assertEquals(FailureKind.REGISTER, PlaybackFailure.classify(wrapped).kind)
    }

    @Test fun forbiddenRangeRequestMeansTheLinkExpired() {
        assertEquals(FailureKind.EXPIRED, PlaybackFailure.classify(IOException("视频服务器不支持分段读取（HTTP 403）")).kind)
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
}
