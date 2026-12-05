// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DeviceSessionTest {
    private class Memory(var stored: StoredDevice = StoredDevice()) : DeviceStorage {
        var writes = 0
        override fun read() = stored
        override fun write(device: StoredDevice) { stored = device; writes++ }
    }

    private val registrations = AtomicInteger()
    private fun repository(fail: Boolean = false) = ContentRepository(OkHttpClient.Builder().addInterceptor { chain ->
        val body = if (!fail && chain.request().url.encodedPath == "/service/2/device_register/") {
            val n = registrations.incrementAndGet()
            """{"device_id_str":"700000000000000$n","install_id_str":"800000000000000$n"}"""
        } else ""
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody()).build()
    }.build()).apply { pause = {} }

    @Test fun profileIsGeneratedOnceWithHardwareFieldsAndPersisted() {
        val memory = Memory()
        val session = DeviceSession(memory, mapOf("device_type" to "AFTGOLD01", "os_api" to "30", "rom_version" to ""))
        val first = session.profile()
        assertTrue(first["cdid"].orEmpty().isNotBlank())
        assertEquals(16, first["openudid"]!!.length)
        assertEquals("AFTGOLD01", first["device_type"])
        assertFalse("blank hardware values are dropped", "rom_version" in first)
        assertEquals(first, session.profile())
        assertEquals(1, memory.writes)
        assertEquals(first, DeviceSession(memory, emptyMap()).profile())
    }

    @Test fun malformedIdsAreNotRegistered() {
        val session = DeviceSession(Memory(StoredDevice("123", "8000000000000001")), emptyMap())
        assertFalse(session.registered)
        assertEquals(emptyMap<String, String>(), session.identity())
    }

    @Test fun ensureRegisteredRegistersOnceEvenWhenCalledConcurrently() {
        val memory = Memory()
        val session = DeviceSession(memory, emptyMap())
        val repo = repository()
        session.attach(repo)
        val pool = Executors.newFixedThreadPool(4)
        val results = (1..4).map { pool.submit<Boolean> { session.ensureRegistered(repo) } }.map { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(listOf(true, true, true, true), results)
        assertEquals(1, registrations.get())
        assertEquals("7000000000000001", memory.stored.deviceId)
        assertEquals("8000000000000001", memory.stored.installId)
        assertEquals(mapOf("device_id" to "7000000000000001", "iid" to "8000000000000001"), repo.deviceIdentity)
    }

    @Test fun failedRegistrationReturnsFalseAndKeepsStorageEmpty() {
        val memory = Memory()
        val session = DeviceSession(memory, emptyMap())
        assertFalse(session.ensureRegistered(repository(fail = true)))
        assertEquals("", memory.stored.deviceId)
    }

    @Test fun attachHandsTheStoredIdentityToTheRepositoryAndPersistsRotation() {
        val profile = mapOf("cdid" to "c", "openudid" to "0000000000000001")
        val memory = Memory(StoredDevice("7000000000000009", "8000000000000009", "egdi-old", profile))
        val session = DeviceSession(memory, emptyMap())
        val repo = repository()
        session.attach(repo)
        assertEquals(profile, repo.registerProfile)
        assertEquals("egdi-old", repo.deviceEgdi)
        assertEquals("7000000000000009", repo.deviceIdentity["device_id"])

        val rotatedProfile = mapOf("cdid" to "new", "openudid" to "0000000000000002")
        repo.onIdentityRotated!!(DeviceRegister.Registered("7000000000000010", "8000000000000010", egdi = "egdi-new"), rotatedProfile)
        assertEquals(StoredDevice("7000000000000010", "8000000000000010", "egdi-new", rotatedProfile), memory.stored)
        assertEquals("egdi-new", session.egdi())
        assertEquals("7000000000000010", session.identity()["device_id"])
    }
}
