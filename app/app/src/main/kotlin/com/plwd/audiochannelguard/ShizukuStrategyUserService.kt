package com.plwd.audiochannelguard

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.os.IBinder
import android.os.Process
import android.util.Log
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's privileged shell/root process so it can call Android
 * system routing APIs (MODIFY_AUDIO_ROUTING / QUERY_AUDIO_STATE) on Android 13-16
 * without hidden-API bypasses inside the app process.
 */
@SuppressLint("PrivateApi")
class ShizukuStrategyUserService : IShizukuStrategyService.Stub() {

    companion object {
        private const val TAG = "ShizukuStrategySvc"
        private const val AUDIO_SERVICE_NAME = "audio"
        private const val ROLE_OUTPUT = 2
        private const val AUDIO_STATUS_SUCCESS = 0
    }

    override fun probePermissions(): String {
        return try {
            val uid = Process.myUid()
            val strategyId = findAccessibilityStrategyId()
            if (strategyId < 0) {
                return "error:未找到无障碍音频策略(uid=$uid)"
            }
            val audioService = resolveAudioService()
                ?: return "error:无法获取 AudioService(uid=$uid)"
            val getter = audioService.javaClass.getMethod(
                "getPreferredDevicesForStrategy",
                Int::class.javaPrimitiveType,
            )
            getter.invoke(audioService, strategyId)
            "ok"
        } catch (exception: Throwable) {
            val cause = exception.cause ?: exception
            Log.w(TAG, "probePermissions failed", cause)
            "error:${cause.javaClass.simpleName}:${cause.message.orEmpty()}"
        }
    }

    override fun findAccessibilityStrategyId(): Int {
        return try {
            val strategyClass = Class.forName("android.media.audiopolicy.AudioProductStrategy")
            val getStrategies = strategyClass.getMethod("getAudioProductStrategies")
            val supportsAttributes = strategyClass.getMethod(
                "supportsAudioAttributes",
                AudioAttributes::class.java,
            )
            val getId = strategyClass.getMethod("getId")

            val accessibilityAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val strategies = getStrategies.invoke(null) as? List<*> ?: return -1
            for (strategy in strategies) {
                if (strategy == null) continue
                val matches = supportsAttributes.invoke(strategy, accessibilityAttrs) as? Boolean ?: false
                if (matches) {
                    val id = getId.invoke(strategy) as? Int ?: continue
                    if (id >= 0) return id
                }
            }
            -1
        } catch (exception: Throwable) {
            Log.w(TAG, "findAccessibilityStrategyId failed", exception.cause ?: exception)
            -1
        }
    }

    override fun getPreferredDevices(strategyId: Int): Array<String> {
        if (strategyId < 0) return emptyArray()
        return try {
            val audioService = resolveAudioService() ?: return emptyArray()
            val getter = audioService.javaClass.getMethod(
                "getPreferredDevicesForStrategy",
                Int::class.javaPrimitiveType,
            )
            val list = getter.invoke(audioService, strategyId) as? List<*> ?: return emptyArray()
            val result = mutableListOf<String>()
            for (item in list) {
                if (item == null) continue
                val role = item.javaClass.getMethod("getRole").invoke(item) as? Int ?: ROLE_OUTPUT
                val type = item.javaClass.getMethod("getType").invoke(item) as? Int ?: continue
                val address = item.javaClass.getMethod("getAddress").invoke(item) as? String ?: ""
                result.add(StrategyDeviceSpec(role = role, type = type, address = address).encode())
            }
            result.toTypedArray()
        } catch (exception: Throwable) {
            Log.w(TAG, "getPreferredDevices failed", exception.cause ?: exception)
            emptyArray()
        }
    }

    override fun applyPreferredDevice(
        strategyId: Int,
        deviceType: Int,
        address: String?,
    ): Boolean {
        if (strategyId < 0) return false
        return try {
            val audioService = resolveAudioService() ?: return false
            val attr = createDeviceAttributes(
                role = ROLE_OUTPUT,
                type = deviceType,
                address = address.orEmpty(),
            ) ?: return false
            val setter = audioService.javaClass.getMethod(
                "setPreferredDevicesForStrategy",
                Int::class.javaPrimitiveType,
                List::class.java,
            )
            val status = setter.invoke(audioService, strategyId, listOf(attr)) as? Int
            status == AUDIO_STATUS_SUCCESS
        } catch (exception: Throwable) {
            Log.w(TAG, "applyPreferredDevice failed", exception.cause ?: exception)
            false
        }
    }

    override fun restorePreferredDevices(
        strategyId: Int,
        previousDevices: Array<String>?,
    ): Boolean {
        if (strategyId < 0) return false
        return try {
            val audioService = resolveAudioService() ?: return false
            val decoded = previousDevices
                ?.mapNotNull { StrategyDeviceSpec.decode(it) }
                .orEmpty()
            if (decoded.isEmpty()) {
                return removePreferredDevices(audioService, strategyId)
            }
            val attrs = decoded.mapNotNull { spec ->
                createDeviceAttributes(spec.role, spec.type, spec.address)
            }
            if (attrs.isEmpty()) {
                return removePreferredDevices(audioService, strategyId)
            }
            val setter = audioService.javaClass.getMethod(
                "setPreferredDevicesForStrategy",
                Int::class.javaPrimitiveType,
                List::class.java,
            )
            val status = setter.invoke(audioService, strategyId, attrs) as? Int
            status == AUDIO_STATUS_SUCCESS
        } catch (exception: Throwable) {
            Log.w(TAG, "restorePreferredDevices failed", exception.cause ?: exception)
            false
        }
    }

    override fun destroy() {
        exitProcess(0)
    }

    private fun removePreferredDevices(audioService: Any, strategyId: Int): Boolean {
        return try {
            val remover = audioService.javaClass.getMethod(
                "removePreferredDevicesForStrategy",
                Int::class.javaPrimitiveType,
            )
            val status = remover.invoke(audioService, strategyId) as? Int
            status == AUDIO_STATUS_SUCCESS
        } catch (_: NoSuchMethodException) {
            val setter = audioService.javaClass.getMethod(
                "setPreferredDevicesForStrategy",
                Int::class.javaPrimitiveType,
                List::class.java,
            )
            val status = setter.invoke(audioService, strategyId, emptyList<Any>()) as? Int
            status == AUDIO_STATUS_SUCCESS
        }
    }

    private fun createDeviceAttributes(role: Int, type: Int, address: String): Any? {
        val attrClass = Class.forName("android.media.AudioDeviceAttributes")
        val ctor = attrClass.getConstructor(
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            String::class.java,
        )
        return ctor.newInstance(role, type, address)
    }

    private fun resolveAudioService(): Any? {
        val smClass = Class.forName("android.os.ServiceManager")
        val getService = smClass.getMethod("getService", String::class.java)
        val binder = getService.invoke(null, AUDIO_SERVICE_NAME) as? IBinder ?: return null
        val stubClass = Class.forName("android.media.IAudioService\$Stub")
        val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
        return asInterface.invoke(null, binder)
    }
}
