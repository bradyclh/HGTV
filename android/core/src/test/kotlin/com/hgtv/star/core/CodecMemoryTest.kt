// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CodecMemoryTest {
    private class Memory(var text: String? = null) : TextStorage {
        override fun read() = text
        override fun write(value: String) { text = value }
    }

    @Test fun seasonsOfTheSameSeriesShareOneEntry() {
        val memory = CodecMemory(Memory())
        memory.record("末世选择，从解析神明开始成神", PlaybackMethod("v5:player", "bytevc1"))
        assertEquals(PlaybackMethod("v5:player", "bytevc1"), memory.get("末世选择,从解析神明开始成神第二季"))
        assertNull(memory.get("另一部剧"))
    }

    @Test fun survivesRestartAndCanForget() {
        val disk = Memory()
        CodecMemory(disk).record("甲剧", PlaybackMethod("v5:single", "h264"))
        val reopened = CodecMemory(disk)
        assertEquals(PlaybackMethod("v5:single", "h264"), reopened.get("甲剧 第2季"))
        reopened.forget("甲剧")
        assertNull(CodecMemory(disk).get("甲剧"))
    }

    @Test fun keepsOnlyTheMostRecentlyUsedSeries() {
        val memory = CodecMemory(Memory(), limit = 2)
        memory.record("甲", PlaybackMethod("a", "bytevc1"))
        memory.record("乙", PlaybackMethod("b", "bytevc1"))
        memory.get("甲")
        memory.record("丙", PlaybackMethod("c", "bytevc1"))
        assertNull(memory.get("乙"))
        assertEquals("a", memory.get("甲")!!.route)
    }

    @Test fun blankRoutesAndCorruptStorageAreIgnored() {
        val memory = CodecMemory(Memory("not json"))
        memory.record("甲", PlaybackMethod("", "bytevc1"))
        assertNull(memory.get("甲"))
    }
}
