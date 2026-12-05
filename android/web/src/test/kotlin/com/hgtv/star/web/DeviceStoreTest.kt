// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.web

import com.hgtv.star.core.ContentRepository
import com.hgtv.star.core.DeviceRegister
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DeviceStoreTest {
    /** 換身分後落盤：重開伺服器（新的 session）讀回的是新裝置、新檔案與新 egdi。 */
    @Test fun rotatedIdentitySurvivesRestart() {
        val file=File(Files.createTempDirectory("hgtv-device").toFile(),"device.json")
        val session=DeviceStore.session(file)
        val repository=ContentRepository()
        session.attach(repository)
        repository.onIdentityRotated!!(DeviceRegister.Registered("7000000000000001","8000000000000001",egdi="egdi-1"),
            mapOf("cdid" to "new-cdid","openudid" to "00000000000000ab"))
        val reopened=DeviceStore.session(file)
        assertEquals(mapOf("device_id" to "7000000000000001","iid" to "8000000000000001"),reopened.identity())
        assertEquals("new-cdid",reopened.profile()["cdid"])
        val fresh=ContentRepository()
        reopened.attach(fresh)
        assertEquals("egdi-1",fresh.deviceEgdi)
    }

    /** 舊版 device.json（欄位名相同）照樣讀得回來，升級不會重新註冊。 */
    @Test fun legacyFileIsReadAsIs() {
        val file=File(Files.createTempDirectory("hgtv-device").toFile(),"device.json")
        file.writeText("""{"device_id":"7000000000000002","iid":"8000000000000002","egdi":"e","profile":{"cdid":"c","openudid":"0000000000000003","device_type":"25053RT47C"}}""")
        val session=DeviceStore.session(file)
        assertEquals(true,session.registered)
        assertEquals("25053RT47C",session.profile()["device_type"])
    }
}
