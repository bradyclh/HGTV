// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.tv

import android.content.Context
import com.hgtv.star.core.ThemePalette

/**
 * 电视的主题就是 core 的 [ThemePalette]（色票与衍生色在 core，网页版共用同一份）。
 * 保留这个名字，界面代码不用跟着改。
 */
internal typealias TvTheme = ThemePalette

/**
 * 主题偏好的落盘：一个独立的小 SharedPreferences 文件。
 *
 * 主题是纯界面偏好，因此**不进** `com.hgtv.star.core` 的 `Library`：
 * 那里装的是内容与观看记录，还要参与手机备份的合并与冲突处理，
 * 让一套配色跟着备份一起在设备之间搬家没有意义。
 *
 * 读取是同步的，因为它必须在 `MainActivity.onCreate` 建视图之前完成——
 * 一个只有一项的小文件，代价是一次很短的磁盘读。
 */
internal object TvThemeStore {
    private const val FILE = "native-theme-v1"
    private const val KEY = "theme"

    fun load(context: Context): TvTheme = context
        .getSharedPreferences(FILE, Context.MODE_PRIVATE)
        .getString(KEY, null)
        .let(TvTheme::of)

    fun save(context: Context, theme: TvTheme) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, theme.storedValue)
            .apply()
    }
}
