// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

/**
 * 一台设备落盘的样子：平台注册下发的 `device_id` / `install_id` / `klink_egdi`，
 * 以及随注册请求发出去的设备档案（机型 / 系统 / `cdid` / `openudid` …，**不含** id）。
 * 空字符串 / 空表 = 还没有。
 */
data class StoredDevice(
    val deviceId: String = "",
    val installId: String = "",
    val egdi: String = "",
    val profile: Map<String, String> = emptyMap()
)

/**
 * 设备身份的**存取**：电视用 SharedPreferences，网页版用 JSON 文件。
 * 只管读写一份 [StoredDevice]，规则（何时注册、何时换身份、怎么交给仓库）都在 [DeviceSession]。
 */
interface DeviceStorage {
    fun read(): StoredDevice
    fun write(device: StoredDevice)
}

/**
 * 设备身份的生命周期，电视与网页版共用这一份实现：
 *
 * 1. **档案**：没有就生成一份（随机 `cdid` / `openudid` + 平台给的硬件字段 [hardware]）并落盘；
 * 2. **注册**：内容接口只认「平台注册过的 `device_id` + `install_id`」，没注册过就匿名注册一次并落盘，
 *    并发调用只发一次请求；
 * 3. **轮换**：播放身份被平台挡掉时仓库会换一台新注册的设备（[ContentRepository.onIdentityRotated]），
 *    新身份、新档案、新 egdi 一起落盘，否则重启又用回被挡的那台；
 * 4. **交给仓库**：[attach] 把档案、身份、egdi 与轮换回调挂到仓库上。
 *
 * 平台改身份规则时只改这里。
 */
class DeviceSession(private val storage: DeviceStorage, private val hardware: Map<String, String>) {
    @Volatile private var current: StoredDevice = storage.read()

    val registered: Boolean
        get() = current.deviceId.matches(DEVICE_NUMBER) && current.installId.matches(DEVICE_NUMBER)

    /** 注册过的那一对；没注册过是空表（不自己编随机 id）。 */
    fun identity(): Map<String, String> =
        if (registered) mapOf("device_id" to current.deviceId, "iid" to current.installId) else emptyMap()

    /** 注册下发的 `klink_egdi`（v5 播放请求要带）；旧版本存下的身份没有，是空字符串。 */
    fun egdi(): String = current.egdi

    /** 注册档案；缺 `cdid` / `openudid`（首次启动或旧数据损坏）就生成一份新的并落盘。 */
    @Synchronized fun profile(): Map<String, String> {
        val stored = current.profile.filterValues { it.isNotBlank() }
        if (stored["cdid"].orEmpty().isNotBlank() && stored["openudid"].orEmpty().isNotBlank()) return stored
        val fresh = linkedMapOf(
            "cdid" to java.util.UUID.randomUUID().toString(),
            "openudid" to "%016x".format(kotlin.random.Random.nextLong())
        )
        hardware.forEach { (key, value) -> if (value.isNotBlank()) fresh[key] = value }
        update(current.copy(profile = fresh))
        return fresh
    }

    /** 把档案、身份、egdi 与轮换回调交给仓库。预取用的临时仓库不该调这个（它们不换身份）。 */
    fun attach(repository: ContentRepository) {
        repository.registerProfile = profile()
        apply(repository)
        repository.onIdentityRotated = { registered, profile ->
            update(StoredDevice(registered.deviceId, registered.installId, registered.egdi, profile))
        }
    }

    /** 只同步身份与 egdi（注册完成后，把新身份交给已经 attach 过的仓库）。 */
    fun apply(repository: ContentRepository) {
        repository.deviceIdentity = identity()
        repository.deviceEgdi = egdi()
    }

    /** 确保注册过：已注册直接返回 true；否则注册一次、落盘并交给 [repository]。失败返回 false，不抛。 */
    @Synchronized fun ensureRegistered(repository: ContentRepository): Boolean {
        if (registered) return true
        val result = runCatching { repository.registerDevice() }.getOrNull() ?: return false
        update(current.copy(deviceId = result.deviceId, installId = result.installId, egdi = result.egdi))
        apply(repository)
        return true
    }

    @Synchronized private fun update(next: StoredDevice) {
        current = next
        storage.write(next)
    }

    companion object {
        /** 平台侧的 `device_id` / `install_id` 形状：15–19 位十进制数字。 */
        val DEVICE_NUMBER = Regex("[0-9]{15,19}")
    }
}
