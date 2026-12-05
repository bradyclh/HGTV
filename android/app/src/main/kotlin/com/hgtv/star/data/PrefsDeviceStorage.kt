// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.data

import com.hgtv.star.core.DeviceStorage
import com.hgtv.star.core.StoredDevice
import org.json.JSONObject

/**
 * 电视版的设备身份存取：`native-session-v1` 里的四个键，键名与旧版本一致（升级不丢身份）。
 * 规则在 core 的 [com.hgtv.star.core.DeviceSession]，这里只读写。
 */
internal class PrefsDeviceStorage(private val prefs: SessionPrefs) : DeviceStorage {
    override fun read(): StoredDevice {
        val profile = runCatching {
            val json = JSONObject(prefs.getString(PROFILE, "").orEmpty())
            json.keys().asSequence().associateWith { json.optString(it) }
        }.getOrDefault(emptyMap())
        return StoredDevice(
            prefs.getString(DEVICE_ID, "").orEmpty(),
            prefs.getString(INSTALL_ID, "").orEmpty(),
            prefs.getString(EGDI, "").orEmpty(),
            profile
        )
    }

    override fun write(device: StoredDevice) {
        val profile = JSONObject().apply { device.profile.forEach { (key, value) -> put(key, value) } }
        prefs.edit()
            .putString(DEVICE_ID, device.deviceId)
            .putString(INSTALL_ID, device.installId)
            .putString(EGDI, device.egdi)
            .putString(PROFILE, profile.toString())
            .apply()
    }

    private companion object {
        const val DEVICE_ID = "registered-device-id"
        const val INSTALL_ID = "registered-install-id"
        const val EGDI = "registered-egdi"
        const val PROFILE = "device-profile"
    }
}
