// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryRulesTest {
    @Test fun onlyStrictlyNewerRecordsReplace() {
        assertTrue(LibraryRules.replaces(null, 1))
        assertTrue(LibraryRules.replaces(100, 101))
        assertFalse(LibraryRules.replaces(100, 100))
        assertFalse(LibraryRules.replaces(100, 99))
    }

    @Test fun unionKeepsPrimaryFirstDeduplicatesAndCaps() {
        assertEquals(listOf("a", "b", "c"), LibraryRules.unionFirst(listOf("a", "b"), listOf("b", "c", "d"), 3) { it })
    }

    @Test fun mostRecentKeepsTheNewest() {
        assertEquals(listOf(30L, 20L), LibraryRules.mostRecent(listOf(10L, 30L, 20L), 2) { it })
    }

    @Test fun coversMustBePublicHttps() {
        assertEquals("https://p3.example.com/a.jpg", LibraryRules.cleanCover("https://p3.example.com/a.jpg"))
        listOf("http://p3.example.com/a.jpg", "https://192.168.1.1/a.jpg", "https://localhost/a.jpg",
            "https://nas.local/a.jpg", "https://user:pw@example.com/a.jpg", "javascript:alert(1)").forEach {
            assertEquals(it, "", LibraryRules.cleanCover(it))
        }
    }

    @Test fun textDropsControlCharactersAndIsTruncated() {
        assertEquals("a b", LibraryRules.cleanText("a\u0000b", 10))
        assertEquals("abc", LibraryRules.cleanText("abcdef", 3))
    }
}
