// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.web

import com.hgtv.star.core.DeviceSession
import com.hgtv.star.core.DeviceStorage
import com.hgtv.star.core.StoredDevice
import org.json.JSONObject
import java.io.File

/**
 * 網頁版的裝置身分存取：一個 JSON 檔（預設 `~/.hgtv-web/device.json`），欄位名與舊版相同。
 *
 * 註冊、換身分、交給倉庫的規則都在 core 的 [DeviceSession]（與電視版共用），這裡只讀寫。
 */
class DeviceStore(private val file: File) : DeviceStorage {
    override fun read(): StoredDevice {
        val json = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
        val profile = json.optJSONObject("profile")
        return StoredDevice(
            json.optString("device_id"), json.optString("iid"), json.optString("egdi"),
            profile?.keys()?.asSequence()?.associateWith { profile.optString(it) }.orEmpty()
        )
    }

    @Synchronized override fun write(device: StoredDevice) {
        val json = JSONObject().put("device_id", device.deviceId).put("iid", device.installId).put("egdi", device.egdi)
            .put("profile", JSONObject(device.profile as Map<*, *>))
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(json.toString(2)); temp.renameTo(file)
    }

    companion object {
        /** 網頁版註冊用的硬體欄位（伺服器跑在 Mac 上，沿用一台常見手機的型號）。 */
        val HARDWARE = linkedMapOf(
            "device_type" to "25053RT47C",
            "device_brand" to "Redmi",
            "os_version" to "16",
            "os_api" to "36",
            "rom_version" to "BP2A.250605.031.A3 release-keys"
        )

        fun session(file: File) = DeviceSession(DeviceStore(file), HARDWARE)
    }
}
