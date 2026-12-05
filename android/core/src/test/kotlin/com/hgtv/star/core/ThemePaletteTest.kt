// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemePaletteTest {
    @Test fun defaultIsCinemaGoldAndUnknownValuesFallBack() {
        assertEquals(ThemePalette.CINEMA_GOLD, ThemePalette.fallback)
        assertEquals(ThemePalette.GRAPHITE, ThemePalette.of("graphite"))
        assertEquals(ThemePalette.CINEMA_GOLD, ThemePalette.of("no-such-theme"))
    }

    /** 衍生色改成纯整数运算后，与原本 android.graphics.Color 的结果一致（逐通道线性混合、不透明）。 */
    @Test fun derivedColorsAreOpaqueChannelMixes() {
        val gold = ThemePalette.CINEMA_GOLD
        // base #111113 → light #1F1F23，72%：0x11+(0x1F-0x11)*.72 = 0x1B（截断）
        assertEquals(0xFF1B1B1E.toInt(), gold.surfaceHigh)
        assertEquals(0xFF, (gold.surface ushr 24) and 0xFF)
        assertEquals(0xB2, (gold.textDim ushr 24) and 0xFF)
    }

    @Test fun webCssUsesTheSamePalette() {
        val css = ThemePalette.CINEMA_GOLD.cssVariables()
        assertTrue(css, css.startsWith(":root {"))
        assertTrue(css, css.contains("--bg: #111113;"))
        assertTrue(css, css.contains("--accent: #f2c14e;"))
        assertTrue(css, css.contains("--on-accent: #1a1406;"))
        assertTrue(css, css.contains("color-scheme: dark;"))
        assertTrue(css, css.contains("--text-dim: rgba(242, 240, 234, 0.698);"))
    }
}
