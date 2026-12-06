package com.esp32car.rc.data

import android.content.Context
import com.esp32car.rc.model.CarProfile
import org.json.JSONArray
import org.json.JSONObject

/**
 * 多车配置的 SharedPreferences 持久化层。
 *
 * 与旧版 CarViewModel 共用 "esp32car_prefs" 文件；读取时兼容旧键 "pin"、"gh_manifest"，
 * 保存/切换车辆时同步回写这两个旧键，保证旧调用方无感升级。
 */
class CarProfileRepository(context: Context) {
    companion object {
        const val PREFS_NAME = "esp32car_prefs"
        const val KEY_PROFILES = "car_profiles"
        const val KEY_SELECTED_ID = "car_profile_selected_id"
        const val KEY_DEVICE_LABEL = "device_label"
        const val KEY_LEGACY_PIN = "pin"
        const val KEY_LEGACY_GH = "gh_manifest"
        const val DEFAULT_CAR_IP = "192.168.4.1"
        const val DEFAULT_MIRROR_PREFIX = "https://ghfast.top/"
        const val DEFAULT_LAN_MANIFEST_URL = "http://192.168.31.100:8080/manifest.json"

        /** 默认 GitHub 清单地址（与 model 层常量同源）。 */
        const val DEFAULT_GH_MANIFEST_URL =
            com.esp32car.rc.model.DEFAULT_GH_MANIFEST_URL
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 读取全部车辆配置；为空时按旧键构造一个默认档案（不自动写入）。 */
    fun getProfiles(): List<CarProfile> {
        val raw = prefs.getString(KEY_PROFILES, null)
        if (!raw.isNullOrBlank()) {
            val arr = runCatching { JSONArray(raw) }.getOrNull()
            if (arr != null) {
                val list = (0 until arr.length()).mapNotNull { i ->
                    runCatching { jsonToProfile(arr.getJSONObject(i)) }.getOrNull()
                }
                if (list.isNotEmpty()) return list
            }
        }
        return listOf(defaultProfileFromLegacy())
    }

    /** 覆盖保存车辆列表。 */
    fun saveProfiles(profiles: List<CarProfile>) {
        val arr = JSONArray()
        profiles.forEach { arr.put(profileToJson(it)) }
        prefs.edit().putString(KEY_PROFILES, arr.toString()).apply()
        syncLegacyKeys()
    }

    /** 当前选中的车辆；找不到记录时回退到列表第一项。 */
    fun getSelectedProfile(): CarProfile {
        val id = prefs.getString(KEY_SELECTED_ID, null)
        val profiles = getProfiles()
        return profiles.firstOrNull { it.id == id } ?: profiles.first()
    }

    /** 仅切换选中项（按 id）。 */
    fun selectProfile(id: String) {
        prefs.edit().putString(KEY_SELECTED_ID, id).apply()
        syncLegacyKeys()
    }

    /** 新增或按 id 更新一辆车，并将其设为当前选中。 */
    fun setSelectedProfile(profile: CarProfile) {
        addOrUpdateProfile(profile)
        selectProfile(profile.id)
    }

    /** 新增或按 id 更新一辆车（不改变当前选中项）。 */
    fun addOrUpdateProfile(profile: CarProfile) {
        val current = getProfiles().toMutableList()
        val idx = current.indexOfFirst { it.id == profile.id }
        if (idx >= 0) current[idx] = profile else current.add(profile)
        saveProfiles(current)
    }

    /** 删除一辆车；若删除的是当前车辆则自动选中剩余第一辆。返回是否成功删除。 */
    fun removeProfile(id: String): Boolean {
        val current = getProfiles()
        if (current.none { it.id == id }) return false
        val remains = current.filter { it.id != id }
        if (remains.isEmpty()) return false // 至少保留一辆车
        saveProfiles(remains)
        if (prefs.getString(KEY_SELECTED_ID, null) == id) selectProfile(remains.first().id)
        return true
    }

    /** 全局设备标签；未设置时回退到当前车辆档案里的 deviceLabel。 */
    fun getDeviceLabel(): String {
        val global = prefs.getString(KEY_DEVICE_LABEL, "").orEmpty()
        return global.ifBlank { getSelectedProfile().deviceLabel }
    }

    /** 设置全局设备标签，并同步到当前车辆档案。 */
    fun setDeviceLabel(label: String) {
        prefs.edit().putString(KEY_DEVICE_LABEL, label).apply()
        val selected = getSelectedProfile()
        addOrUpdateProfile(selected.copy(deviceLabel = label))
    }

    /** 兼容读取旧键 pin（取当前车辆档案值，缺省回退旧键）。 */
    fun getPin(): String {
        val fromProfile = getSelectedProfile().pin
        return fromProfile.ifBlank { prefs.getString(KEY_LEGACY_PIN, "").orEmpty() }
    }

    /** 兼容读取旧键 gh_manifest；默认 GitHub 清单地址。 */
    fun getGhManifestUrl(): String {
        val fromProfile = getSelectedProfile().ghManifestUrl
        return fromProfile.ifBlank {
            prefs.getString(KEY_LEGACY_GH, "").orEmpty().ifBlank { DEFAULT_GH_MANIFEST_URL }
        }
    }

    /**
     * 从旧键迁移：若尚无多车列表或选中项，就用旧 pin / gh_manifest 建立默认档案并落盘。
     * 返回迁移后当前选中的车辆。
     */
    fun migrateLegacy(): CarProfile {
        if (prefs.getString(KEY_SELECTED_ID, null).isNullOrBlank() ||
            prefs.getString(KEY_PROFILES, null).isNullOrBlank()
        ) {
            val fallback = defaultProfileFromLegacy()
            saveProfiles(listOf(fallback))
            selectProfile(fallback.id)
        }
        return getSelectedProfile()
    }

    /** 清空本仓库管理的全部配置（含旧键）。 */
    fun clearAll() {
        prefs.edit()
            .remove(KEY_PROFILES)
            .remove(KEY_SELECTED_ID)
            .remove(KEY_DEVICE_LABEL)
            .remove(KEY_LEGACY_PIN)
            .remove(KEY_LEGACY_GH)
            .apply()
    }

    private fun defaultProfileFromLegacy(): CarProfile {
        val legacyPin = prefs.getString(KEY_LEGACY_PIN, "").orEmpty()
        val legacyGh = prefs.getString(KEY_LEGACY_GH, "").orEmpty()
        return CarProfile(
            pin = legacyPin,
            ghManifestUrl = legacyGh.ifBlank { DEFAULT_GH_MANIFEST_URL },
            deviceLabel = prefs.getString(KEY_DEVICE_LABEL, "").orEmpty()
        )
    }

    /** 把当前选中车辆的 pin / ghManifestUrl 同步回旧键，供旧版 ViewModel 读取。 */
    private fun syncLegacyKeys() {
        val p = getSelectedProfile()
        prefs.edit()
            .putString(KEY_LEGACY_PIN, p.pin)
            .putString(KEY_LEGACY_GH, p.ghManifestUrl)
            .apply()
    }

    private fun profileToJson(p: CarProfile): JSONObject = JSONObject()
        .put("id", p.id)
        .put("name", p.name)
        .put("carIp", p.carIp)
        .put("pin", p.pin)
        .put("useLanSource", p.useLanSource)
        .put("ghManifestUrl", p.ghManifestUrl)
        .put("mirrorPrefix", p.mirrorPrefix)
        .put("useMirror", p.useMirror)
        .put("lanManifestUrl", p.lanManifestUrl)
        .put("deviceLabel", p.deviceLabel)

    private fun jsonToProfile(o: JSONObject): CarProfile = CarProfile(
        id = o.optString("id", "default"),
        name = o.optString("name", "默认小车"),
        carIp = o.optString("carIp", DEFAULT_CAR_IP),
        pin = o.optString("pin", ""),
        useLanSource = o.optBoolean("useLanSource", false),
        ghManifestUrl = o.optString("ghManifestUrl", DEFAULT_GH_MANIFEST_URL),
        mirrorPrefix = o.optString("mirrorPrefix", DEFAULT_MIRROR_PREFIX),
        useMirror = o.optBoolean("useMirror", true),
        lanManifestUrl = o.optString("lanManifestUrl", DEFAULT_LAN_MANIFEST_URL),
        deviceLabel = o.optString("deviceLabel", "")
    )
}
