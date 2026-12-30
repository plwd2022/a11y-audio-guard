package com.plwd.audiochannelguard

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import rikka.shizuku.Shizuku

/**
 * Manages the optional Android 13-16 Shizuku accessibility strategy backend.
 * Always fails soft and never throws into the monitor loop; when unavailable,
 * AudioRouteMonitor seamlessly continues using ordinary-permission recovery.
 */
internal class ShizukuStrategyController(
    private val context: Context,
    private val callbackHandler: Handler,
    private val onStateChanged: (ShizukuBackendState, String?) -> Unit,
) {
    companion object {
        private const val TAG = "ShizukuStrategyCtrl"
        const val REQUEST_CODE_PERMISSION = 10042

        fun isPlatformSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        fun requestPermissionIfPossible(): Boolean {
            if (!isPlatformSupported()) return false
            return try {
                if (Shizuku.pingBinder() &&
                    Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
                ) {
                    Shizuku.requestPermission(REQUEST_CODE_PERMISSION)
                    true
                } else {
                    false
                }
            } catch (exception: RuntimeException) {
                Log.w(TAG, "requestPermission failed", exception)
                false
            }
        }
    }

    private var enabled = false
    private var listenersRegistered = false
    private var bindingRequested = false
    private var service: IShizukuStrategyService? = null
    private var accessibilityStrategyId = -1
    private var appliedRecord: StrategyAppliedRecord? = null

    @Volatile
    private var state: ShizukuBackendState = ShizukuBackendState.DISABLED

    @Volatile
    private var stateDetail: String? = null

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuStrategyUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("audio_strategy")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        callbackHandler.post {
            if (enabled) ensureConnected()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        callbackHandler.post {
            service = null
            bindingRequested = false
            accessibilityStrategyId = -1
            // Remote process died; clear local record without calling dead binder.
            appliedRecord = null
            if (enabled) {
                updateState(ShizukuBackendState.NOT_RUNNING)
            }
        }
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode != REQUEST_CODE_PERMISSION) return@OnRequestPermissionResultListener
            callbackHandler.post {
                if (!enabled) return@post
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    ensureConnected()
                } else {
                    updateState(ShizukuBackendState.PERMISSION_REQUIRED, "用户未授权")
                }
            }
        }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            callbackHandler.post {
                bindingRequested = false
                if (!enabled || binder == null) {
                    unbindUserService()
                    return@post
                }
                val remote = IShizukuStrategyService.Stub.asInterface(binder)
                service = remote
                val probe = try {
                    remote.probePermissions()
                } catch (exception: RemoteException) {
                    "error:${exception.javaClass.simpleName}"
                }
                if (probe != "ok") {
                    Log.w(TAG, "Shizuku strategy probe failed: $probe")
                    service = null
                    updateState(
                        ShizukuBackendState.ERROR,
                        probe.removePrefix("error:").ifBlank { "权限校验失败" },
                    )
                    return@post
                }
                val strategyId = try {
                    remote.findAccessibilityStrategyId()
                } catch (_: RemoteException) {
                    -1
                }
                if (strategyId < 0) {
                    service = null
                    updateState(ShizukuBackendState.ERROR, "未找到无障碍策略")
                    return@post
                }
                accessibilityStrategyId = strategyId
                updateState(ShizukuBackendState.READY)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            callbackHandler.post {
                service = null
                bindingRequested = false
                accessibilityStrategyId = -1
                appliedRecord = null
                if (enabled) {
                    updateState(ShizukuBackendState.NOT_RUNNING, "服务已断开")
                }
            }
        }
    }

    fun getState(): ShizukuBackendState = state

    fun getSummary(): String = ShizukuStrategyStateResolver.formatStateSummary(state, stateDetail)

    fun isActiveOrReady(): Boolean =
        enabled && service != null && accessibilityStrategyId >= 0 &&
            (state == ShizukuBackendState.READY || state == ShizukuBackendState.ACTIVE)

    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) {
            if (enabled) ensureConnected()
            return
        }
        this.enabled = enabled
        if (!enabled) {
            restoreIfOwned("关闭 Shizuku 策略锁")
            unbindUserService()
            unregisterListeners()
            updateState(ShizukuBackendState.DISABLED)
            return
        }
        if (!isPlatformSupported()) {
            updateState(ShizukuBackendState.UNSUPPORTED_API)
            return
        }
        registerListeners()
        ensureConnected()
    }

    fun stop() {
        restoreIfOwned("守护停止")
        unbindUserService()
        unregisterListeners()
        enabled = false
        updateState(ShizukuBackendState.DISABLED)
    }

    fun applyForHeadset(deviceType: Int, address: String?): Boolean {
        if (!enabled || !isPlatformSupported()) return false
        val remote = service
        val strategyId = accessibilityStrategyId
        if (remote == null || strategyId < 0) {
            ensureConnected()
            return false
        }
        val targetDevice = StrategyDeviceSpec.output(deviceType, address)
        if (!ShizukuStrategyStateResolver.shouldApply(appliedRecord, strategyId, targetDevice)) {
            updateState(ShizukuBackendState.ACTIVE)
            return true
        }
        return try {
            val previousDevices = appliedRecord?.takeIf { it.strategyId == strategyId }
                ?.previousDevices
                ?: remote.getPreferredDevices(strategyId)
                    .mapNotNull { StrategyDeviceSpec.decode(it) }
            val applied = remote.applyPreferredDevice(
                strategyId,
                targetDevice.type,
                targetDevice.address,
            )
            if (applied) {
                appliedRecord = StrategyAppliedRecord(
                    strategyId = strategyId,
                    previousDevices = previousDevices,
                    appliedDevice = targetDevice,
                )
                updateState(ShizukuBackendState.ACTIVE)
            } else {
                updateState(ShizukuBackendState.ERROR, "策略写入未生效")
            }
            applied
        } catch (exception: RemoteException) {
            Log.w(TAG, "applyForHeadset failed", exception)
            service = null
            appliedRecord = null
            updateState(ShizukuBackendState.ERROR, "远程调用失败")
            false
        }
    }

    fun restoreIfOwned(reason: String): Boolean {
        val record = appliedRecord ?: return false
        val remote = service ?: run {
            appliedRecord = null
            return false
        }
        return try {
            val current = remote.getPreferredDevices(record.strategyId)
                .mapNotNull { StrategyDeviceSpec.decode(it) }
            val action = ShizukuStrategyStateResolver.resolveRestoreAction(record, current)
            val restored = when (action) {
                StrategyRestoreAction.SKIP_NO_RECORD,
                StrategyRestoreAction.SKIP_MODIFIED_BY_OTHERS,
                -> {
                    Log.i(TAG, "Skip strategy restore ($reason): $action")
                    false
                }

                StrategyRestoreAction.CLEAR_PREFERRED -> {
                    remote.restorePreferredDevices(record.strategyId, emptyArray())
                }

                StrategyRestoreAction.RESTORE_PREVIOUS -> {
                    remote.restorePreferredDevices(
                        record.strategyId,
                        record.previousDevices.map { it.encode() }.toTypedArray(),
                    )
                }
            }
            appliedRecord = null
            if (enabled && service != null && accessibilityStrategyId >= 0) {
                updateState(ShizukuBackendState.READY)
            }
            restored
        } catch (exception: RemoteException) {
            Log.w(TAG, "restoreIfOwned failed ($reason)", exception)
            appliedRecord = null
            false
        }
    }

    private fun ensureConnected() {
        if (!enabled) return
        if (!isPlatformSupported()) {
            updateState(ShizukuBackendState.UNSUPPORTED_API)
            return
        }
        val alive = try {
            Shizuku.pingBinder()
        } catch (_: RuntimeException) {
            false
        }
        if (!alive) {
            service = null
            bindingRequested = false
            accessibilityStrategyId = -1
            updateState(ShizukuBackendState.NOT_RUNNING)
            return
        }
        val granted = try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: RuntimeException) {
            false
        }
        if (!granted) {
            updateState(ShizukuBackendState.PERMISSION_REQUIRED)
            return
        }
        if (service != null && accessibilityStrategyId >= 0) {
            return
        }
        if (bindingRequested) return
        bindingRequested = true
        updateState(ShizukuBackendState.BINDING)
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        } catch (exception: RuntimeException) {
            bindingRequested = false
            Log.w(TAG, "bindUserService failed", exception)
            updateState(ShizukuBackendState.ERROR, exception.javaClass.simpleName)
        }
    }

    private fun unbindUserService() {
        if (service == null && !bindingRequested) return
        try {
            Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
        } catch (exception: RuntimeException) {
            Log.w(TAG, "unbindUserService failed", exception)
        } finally {
            service = null
            bindingRequested = false
            accessibilityStrategyId = -1
        }
    }

    private fun registerListeners() {
        if (listenersRegistered) return
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
            listenersRegistered = true
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Failed to register Shizuku listeners", exception)
        }
    }

    private fun unregisterListeners() {
        if (!listenersRegistered) return
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Failed to unregister Shizuku listeners", exception)
        } finally {
            listenersRegistered = false
        }
    }

    private fun updateState(newState: ShizukuBackendState, detail: String? = null) {
        if (state == newState && stateDetail == detail) return
        state = newState
        stateDetail = detail
        onStateChanged(newState, detail)
    }
}
