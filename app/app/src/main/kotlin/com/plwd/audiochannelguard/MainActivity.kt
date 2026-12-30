package com.plwd.audiochannelguard

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "MainActivity"
private const val AUTO_UPDATE_TRIGGER_DEBOUNCE_MS = 10_000L

class MainActivity : ComponentActivity() {

    override fun onResume() {
        super.onResume()
        if (!AudioGuardApp.isTampered && AudioGuardApp.isGuardEnabled(this) && !AudioGuardService.isRunning()) {
            AudioGuardService.start(this)
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        setContent {
            MaterialTheme {
                AudioGuardScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioGuardScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var serviceRunning by remember { mutableStateOf(AudioGuardService.isRunning()) }
    var publicProjectionInput by remember {
        mutableStateOf(defaultGuardPublicProjectionInput(AudioGuardApp.isEnhancedModeEnabled(context)))
    }
    var fixLog by remember { mutableStateOf<List<FixEvent>>(emptyList()) }
    var enhancedEnabled by remember { mutableStateOf(AudioGuardApp.isEnhancedModeEnabled(context)) }
    var classicBluetoothSoftGuardEnabled by remember {
        mutableStateOf(AudioGuardApp.isClassicBluetoothSoftGuardEnabled(context))
    }
    var classicBluetoothWidebandEnabled by remember {
        mutableStateOf(AudioGuardApp.isClassicBluetoothWidebandEnabled(context))
    }
    var shizukuStrategyEnabled by remember {
        mutableStateOf(AudioGuardApp.isShizukuStrategyEnabled(context))
    }
    var shizukuStatusSummary by remember {
        mutableStateOf(
            if (shizukuStrategyEnabled) {
                ShizukuStrategyStateResolver.formatStateSummary(ShizukuBackendState.BINDING)
            } else {
                ShizukuStrategyStateResolver.formatStateSummary(ShizukuBackendState.DISABLED)
            }
        )
    }
    var shizukuNeedsPermission by remember { mutableStateOf(false) }
    var commDeviceName by remember { mutableStateOf("无") }
    var relatedAppHint by remember { mutableStateOf<RelatedAppHint?>(null) }
    var notificationsEnabled by remember { mutableStateOf(AudioGuardService.areNotificationsEnabled(context)) }
    var persistentChannelBlocked by remember {
        mutableStateOf(AudioGuardService.isPersistentChannelBlocked(context))
    }
    var alertChannelBlocked by remember {
        mutableStateOf(AudioGuardService.isAlertChannelBlocked(context))
    }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var isStartingBuiltinDownload by remember { mutableStateOf(false) }
    var updateCheckResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var pendingAutoUpdateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateActionMessage by remember { mutableStateOf<String?>(null) }
    var showInstallPermissionDialog by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showPermissionGuide by remember { mutableStateOf(false) }
    var showPermissionWarning by remember { mutableStateOf(false) }
    var showFixLogDialog by remember { mutableStateOf(false) }
    var appHintActionMessage by remember { mutableStateOf<String?>(null) }
    var lastAutoCheckTriggerAt by remember { mutableStateOf(0L) }
    var tileAdded by remember { mutableStateOf(AudioGuardApp.isTileAdded(context)) }
    var hasObservedDownloadState by rememberSaveable { mutableStateOf(false) }
    var autoInstallHandledFilePath by rememberSaveable { mutableStateOf<String?>(null) }
    val activity = context as? ComponentActivity
    val contentScrollState = rememberScrollState()
    val currentVersionName = remember(context) { getInstalledVersionName(context) }
    val updateChecker = remember(context) { UpdateChecker(context.applicationContext) }
    val updateManager = remember(context) { AppUpdateManager.getInstance(context.applicationContext) }
    val updateDownloadState by updateManager.downloadState.collectAsState()

    // 检查是否需要显示权限引导
    LaunchedEffect(Unit) {
        val allStatus = PermissionChecker.checkAllPermissions(context)
        val hasMissing = allStatus.any { !it.isGranted }
        showPermissionWarning = hasMissing
        if (hasMissing) {
            showPermissionGuide = true
        }
    }

    val refreshState: () -> Unit = {
        serviceRunning = AudioGuardService.isRunning()
        enhancedEnabled = AudioGuardApp.isEnhancedModeEnabled(context)
        classicBluetoothSoftGuardEnabled = AudioGuardApp.isClassicBluetoothSoftGuardEnabled(context)
        classicBluetoothWidebandEnabled = AudioGuardApp.isClassicBluetoothWidebandEnabled(context)
        shizukuStrategyEnabled = AudioGuardApp.isShizukuStrategyEnabled(context)
        notificationsEnabled = AudioGuardService.areNotificationsEnabled(context)
        persistentChannelBlocked = AudioGuardService.isPersistentChannelBlocked(context)
        alertChannelBlocked = AudioGuardService.isAlertChannelBlocked(context)
        val monitor = AudioGuardService.getMonitor()
        if (monitor != null) {
            val uiSnapshot = monitor.getUiStateSnapshot()
            publicProjectionInput = uiSnapshot.publicProjectionInput
            fixLog = uiSnapshot.fixLog
            commDeviceName = uiSnapshot.commDeviceName
            relatedAppHint = uiSnapshot.relatedAppHint
            shizukuStatusSummary = monitor.getShizukuStatusSummary()
            shizukuNeedsPermission =
                shizukuStrategyEnabled &&
                    monitor.getShizukuBackendState() == ShizukuBackendState.PERMISSION_REQUIRED
        } else {
            publicProjectionInput = defaultGuardPublicProjectionInput(enhancedEnabled)
            fixLog = emptyList()
            commDeviceName = "无"
            relatedAppHint = null
            shizukuStatusSummary = ShizukuStrategyStateResolver.formatStateSummary(
                if (shizukuStrategyEnabled) ShizukuBackendState.BINDING else ShizukuBackendState.DISABLED
            )
            shizukuNeedsPermission = false
        }
    }

    fun probeExistingTileIfNeeded() {
        if (tileAdded) return
        AudioFixTile.requestTileRefresh(context)
        scope.launch {
            delay(350L)
            tileAdded = AudioGuardApp.isTileAdded(context)
        }
    }

    LaunchedEffect(Unit) {
        probeExistingTileIfNeeded()
    }

    fun canShowAutoUpdateDialog(): Boolean {
        return updateCheckResult == null &&
            updateActionMessage == null &&
            !showInstallPermissionDialog &&
            !showAbout &&
            !showPermissionGuide &&
            !showFixLogDialog
    }

    fun isAutoUpdateCheckBlockedByDownloadState(): Boolean {
        return updateDownloadState is UpdateDownloadState.Pending ||
            updateDownloadState is UpdateDownloadState.Downloading
    }

    fun showAutoUpdateDialogIfPossible(updateInfo: UpdateInfo) {
        if (!updateChecker.shouldPromptAutoUpdate(updateInfo.latestVersionName)) {
            pendingAutoUpdateInfo = null
            return
        }
        if (updateDownloadState !is UpdateDownloadState.Idle ||
            updateCheckResult != null ||
            updateActionMessage != null ||
            showInstallPermissionDialog
        ) {
            pendingAutoUpdateInfo = null
            return
        }
        if (showAbout || showPermissionGuide || showFixLogDialog) {
            pendingAutoUpdateInfo = updateInfo
            return
        }

        updateChecker.markAutoUpdatePrompted(updateInfo.latestVersionName)
        pendingAutoUpdateInfo = null
        updateCheckResult = UpdateCheckResult.HasUpdate(updateInfo)
    }

    fun handleAutomaticUpdateCheckResult(result: UpdateCheckResult, reason: String) {
        when (result) {
            is UpdateCheckResult.HasUpdate -> {
                Log.i(TAG, "自动检查更新发现新版本($reason): ${result.updateInfo.latestVersionName}")
                updateChecker.recordAutoCheckSuccess()
                showAutoUpdateDialogIfPossible(result.updateInfo)
            }

            is UpdateCheckResult.UpToDate -> {
                Log.i(TAG, "自动检查更新完成($reason): 当前已是最新版本 ${result.updateInfo.latestVersionName}")
                updateChecker.recordAutoCheckSuccess()
            }

            UpdateCheckResult.NoNetwork -> {
                Log.i(TAG, "自动检查更新跳过($reason): 当前网络未就绪")
            }

            is UpdateCheckResult.Error -> {
                Log.w(TAG, "自动检查更新失败($reason): ${result.message}")
                updateChecker.recordAutoCheckFailure()
            }
        }
    }

    fun launchUpdateCheck(isAutomatic: Boolean = false, reason: String = "手动触发") {
        if (isCheckingUpdate) return
        scope.launch {
            if (isAutomatic) {
                if (isAutoUpdateCheckBlockedByDownloadState()) {
                    return@launch
                }
                if (!updateChecker.shouldAutoCheckNow()) {
                    return@launch
                }
            }
            isCheckingUpdate = true
            try {
                val result = updateChecker.checkForUpdates()
                if (isAutomatic) {
                    handleAutomaticUpdateCheckResult(result, reason)
                } else {
                    updateCheckResult = result
                }
            } finally {
                isCheckingUpdate = false
            }
        }
    }

    fun requestAutomaticUpdateCheck(reason: String, delayMillis: Long = 0L) {
        if (isCheckingUpdate || isAutoUpdateCheckBlockedByDownloadState()) return
        val now = System.currentTimeMillis()
        if (now - lastAutoCheckTriggerAt < AUTO_UPDATE_TRIGGER_DEBOUNCE_MS) return
        lastAutoCheckTriggerAt = now
        scope.launch {
            if (delayMillis > 0L) {
                delay(delayMillis)
            }
            launchUpdateCheck(isAutomatic = true, reason = reason)
        }
    }

    fun openUpdateUrl(url: String) {
        if (!openExternalUrl(context, url)) {
            updateCheckResult = UpdateCheckResult.Error("无法打开浏览器，请稍后重试")
        }
    }

    fun startBuiltInDownload(updateInfo: UpdateInfo) {
        if (isStartingBuiltinDownload) return
        scope.launch {
            isStartingBuiltinDownload = true
            try {
                updateManager.startDownload(updateInfo)
                updateCheckResult = null
            } catch (exception: Exception) {
                updateActionMessage = "启动下载失败: ${exception.message}"
            } finally {
                isStartingBuiltinDownload = false
            }
        }
    }

    fun retryBuiltInDownload() {
        if (isStartingBuiltinDownload) return
        scope.launch {
            isStartingBuiltinDownload = true
            try {
                if (!updateManager.retryDownload()) {
                    updateActionMessage = "当前没有可重试的下载任务"
                }
            } catch (exception: Exception) {
                updateActionMessage = "重试下载失败: ${exception.message}"
            } finally {
                isStartingBuiltinDownload = false
            }
        }
    }

    fun cancelBuiltInDownload() {
        scope.launch {
            updateManager.cancelDownload()
        }
    }

    fun installBuiltInDownloadedPackage() {
        scope.launch {
            when (val result = updateManager.installDownloadedApk()) {
                UpdateInstallResult.Started -> {
                    updateActionMessage = "已打开系统安装界面。安装成功后，旧安装包会自动清理。"
                }

                UpdateInstallResult.PermissionRequired -> {
                    showInstallPermissionDialog = true
                }

                is UpdateInstallResult.Error -> {
                    updateActionMessage = result.message
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        requestAutomaticUpdateCheck(reason = "页面首次显示", delayMillis = 1500L)
    }

    LaunchedEffect(
        pendingAutoUpdateInfo,
        updateDownloadState,
        updateCheckResult,
        updateActionMessage,
        showInstallPermissionDialog,
        showAbout,
        showPermissionGuide,
        showFixLogDialog
    ) {
        val pendingUpdateInfo = pendingAutoUpdateInfo ?: return@LaunchedEffect
        if (updateDownloadState !is UpdateDownloadState.Idle) return@LaunchedEffect
        if (!canShowAutoUpdateDialog()) return@LaunchedEffect
        showAutoUpdateDialogIfPossible(pendingUpdateInfo)
    }

    LaunchedEffect(updateDownloadState) {
        val completedState = updateDownloadState as? UpdateDownloadState.Completed
        if (!hasObservedDownloadState) {
            hasObservedDownloadState = true
            autoInstallHandledFilePath = completedState?.filePath
            return@LaunchedEffect
        }

        if (completedState == null) {
            autoInstallHandledFilePath = null
            return@LaunchedEffect
        }

        if (autoInstallHandledFilePath == completedState.filePath) {
            return@LaunchedEffect
        }

        autoInstallHandledFilePath = completedState.filePath
        installBuiltInDownloadedPackage()
    }

    DisposableEffect(activity) {
        if (activity == null) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    AudioGuardService.cancelAlertNotification(context)
                    showPermissionWarning = PermissionChecker.checkAllPermissions(context).any { !it.isGranted }
                    tileAdded = AudioGuardApp.isTileAdded(context)
                    probeExistingTileIfNeeded()
                    AudioGuardService.getMonitor()?.refreshRelatedAppHint()
                    refreshState()
                    requestAutomaticUpdateCheck(reason = "页面恢复")
                }
            }
            activity.lifecycle.addObserver(observer)
            onDispose {
                activity.lifecycle.removeObserver(observer)
            }
        }
    }

    DisposableEffect(Unit) {
        refreshState()
        val statusListener: (GuardStatus) -> Unit = { _ -> refreshState() }
        val fixLogListener: () -> Unit = { refreshState() }
        val enhancedStateListener: (EnhancedState) -> Unit = { refreshState() }
        val relatedAppHintListener: () -> Unit = { refreshState() }
        val listener = object : AudioGuardService.OnServiceRebindListener {
            override fun onRebind(monitor: AudioRouteMonitor) {
                monitor.addStatusListener(statusListener)
                monitor.addFixLogListener(fixLogListener)
                monitor.addEnhancedStateListener(enhancedStateListener)
                monitor.addRelatedAppHintListener(relatedAppHintListener)
                refreshState()
            }
        }
        val monitor = AudioGuardService.getMonitor()
        monitor?.let { listener.onRebind(it) }
        AudioGuardService.addRebindListener(listener)
        onDispose {
            AudioGuardService.removeRebindListener(listener)
            AudioGuardService.getMonitor()?.removeStatusListener(statusListener)
            AudioGuardService.getMonitor()?.removeFixLogListener(fixLogListener)
            AudioGuardService.getMonitor()?.removeEnhancedStateListener(enhancedStateListener)
            AudioGuardService.getMonitor()?.removeRelatedAppHintListener(relatedAppHintListener)
        }
    }

    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    if (showAbout) {
        AboutDialog(
            currentVersionName = currentVersionName,
            onDismiss = { showAbout = false }
        )
    }

    if (showFixLogDialog) {
        FixLogDialog(
            fixLog = fixLog,
            timeFormat = timeFormat,
            onDismiss = { showFixLogDialog = false }
        )
    }
    
    if (showPermissionGuide) {
        PermissionGuideDialog(
            onDismiss = { showPermissionGuide = false },
            onAllPermissionsGranted = { showPermissionGuide = false }
        )
    }

    if (showInstallPermissionDialog) {
        AlertDialog(
            onDismissRequest = { showInstallPermissionDialog = false },
            title = { Text("需要安装权限") },
            text = {
                Text("请先允许本应用安装未知来源应用，授权后再回到这里点击“立即安装”。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showInstallPermissionDialog = false
                        context.startActivity(updateManager.createInstallPermissionSettingsIntent())
                    }
                ) {
                    Text("去设置")
                }
            },
            dismissButton = {
                TextButton(onClick = { showInstallPermissionDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    updateActionMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { updateActionMessage = null },
            title = { Text("更新提示") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { updateActionMessage = null }) {
                    Text("关闭")
                }
            }
        )
    }

    appHintActionMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { appHintActionMessage = null },
            title = { Text("提示") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { appHintActionMessage = null }) {
                    Text("关闭")
                }
            }
        )
    }

    updateCheckResult?.let { result ->
        UpdateCheckDialog(
            result = result,
            isStartingBuiltinDownload = isStartingBuiltinDownload,
            onDismiss = { updateCheckResult = null },
            onOpenUrl = { url ->
                updateCheckResult = null
                openUpdateUrl(url)
            },
            onStartBuiltInDownload = { updateInfo ->
                startBuiltInDownload(updateInfo)
            }
        )
    }

    val guardToggleAction: () -> Unit = {
        val enabled = !serviceRunning
        serviceRunning = enabled
        AudioGuardApp.setGuardEnabled(context, enabled)
        if (enabled) {
            AudioGuardService.start(context)
            ServiceGuard.schedulePeriodicCheck(context)
        } else {
            AudioGuardService.stop(context)
        }
        scope.launch {
            delay(500)
            refreshState()
        }
    }
    val publicProjection = GuardPublicProjectionResolver.resolve(
        serviceRunning = serviceRunning,
        input = publicProjectionInput
    )
    val statusTitle = publicProjection.statusTitle
    val statusSummary = publicProjection.statusSummary
    val showQuickFixAction = publicProjection.showQuickFixAction
    val showTilePrompt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !tileAdded
    val runtimeHintMessage = publicProjection.runtimeHintMessage
    val headsetName = publicProjectionInput.headsetName ?: "未连接"
    val enhancedStateText = enhancedStateToText(publicProjectionInput.enhancedState)
    val heldRouteMessage = publicProjectionInput.heldRouteMessage
    val canManualReleaseHeldRoute = publicProjectionInput.canManuallyReleaseHeldRoute
    val notificationSummary = guardNotificationSummary(
        notificationsEnabled = notificationsEnabled,
        persistentChannelBlocked = persistentChannelBlocked,
        alertChannelBlocked = alertChannelBlocked
    )
    val notificationModeLabel = guardNotificationModeLabel(
        notificationsEnabled = notificationsEnabled,
        persistentChannelBlocked = persistentChannelBlocked,
        alertChannelBlocked = alertChannelBlocked
    )
    val toolsSubtitle = if (tileAdded) {
        "控制中心磁贴已添加，可直接在下拉快捷开关保护。"
    } else {
        null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            PermissionWarningBar(
                showWarning = showPermissionWarning,
                onClick = { showPermissionGuide = true }
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(contentScrollState)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                StatusSummaryCard(
                    serviceRunning = serviceRunning,
                    statusTitle = statusTitle,
                    statusSummary = statusSummary,
                    showQuickFixAction = showQuickFixAction,
                    onToggle = guardToggleAction,
                    onQuickFix = {
                        AudioGuardService.getMonitor()?.fixNow()
                        refreshState()
                    }
                )

                UpdateDownloadCard(
                    state = updateDownloadState,
                    isStartingDownload = isStartingBuiltinDownload,
                    onRetry = { retryBuiltInDownload() },
                    onCancelOrClear = { cancelBuiltInDownload() },
                    onInstall = { installBuiltInDownloadedPackage() },
                    onOpenReleasePage = { url -> openUpdateUrl(url) },
                    context = context
                )

                if (showTilePrompt) {
                    SectionSurface(
                        title = "控制中心磁贴"
                    ) {
                        MergedTextBlock {
                            Text(
                                "还没添加控制中心磁贴。添加后可直接在下拉快捷开关保护，不用每次打开应用。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                val statusBarManager = context.getSystemService(StatusBarManager::class.java)
                                statusBarManager.requestAddTileService(
                                    ComponentName(context, AudioFixTile::class.java),
                                    context.getString(R.string.tile_label),
                                    Icon.createWithResource(context, R.drawable.ic_headset),
                                    context.mainExecutor
                                ) { resultCode ->
                                    if (resultCode == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
                                        resultCode == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
                                    ) {
                                        tileAdded = true
                                        AudioGuardApp.setTileAdded(context, true)
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("添加控制中心磁贴")
                        }
                    }
                }

                if (serviceRunning) {
                    SectionSurface(
                        title = "当前情况"
                    ) {
                        MergedTextBlock(
                            modifier = Modifier.fillMaxWidth(),
                            verticalSpacing = 6.dp
                        ) {
                            Text(
                                "当前耳机：$headsetName",
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Text(
                                "增强保护：$enhancedStateText",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "系统当前设备：$commDeviceName",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            runtimeHintMessage?.let { message ->
                                Text(
                                    message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    if (canManualReleaseHeldRoute || relatedAppHint != null) {
                        SectionSurface(
                            title = "进一步处理"
                        ) {
                            relatedAppHint?.let { hint ->
                                RelatedAppHintCard(
                                    hint = hint,
                                    onOpenAppDetails = { packageName ->
                                        if (!openApplicationDetails(context, packageName)) {
                                            appHintActionMessage = "无法打开该应用的系统设置，请手动前往系统设置处理"
                                        }
                                    },
                                    onOpenUsageAccessSettings = {
                                        if (!openUsageAccessSettings(context)) {
                                            appHintActionMessage = "无法打开应用使用情况访问设置，请手动前往系统设置处理"
                                        }
                                    }
                                )
                            }

                            if (relatedAppHint != null && canManualReleaseHeldRoute) {
                                HorizontalDivider()
                            }

                            heldRouteMessage?.let { message ->
                                MergedTextBlock {
                                    Text(
                                        message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }

                            if (canManualReleaseHeldRoute) {
                                OutlinedButton(
                                    onClick = {
                                        AudioGuardService.requestReleaseHeldRoute(context)
                                        scope.launch {
                                            delay(700)
                                            refreshState()
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("尝试解除外放占用")
                                }
                            }
                        }
                    }
                }

                SectionSurface(
                    title = "高级与实验功能",
                    subtitle = "一般不用改；只有普通保护不够稳时再试"
                ) {
                    SettingsToggleRow(
                        checked = enhancedEnabled,
                        title = "增强保护（实验性）",
                        summary = "会更主动地把读屏声音拉回耳机，通常更稳。代价是可能影响外放、部分语音场景，也可能让经典蓝牙音质暂时变差。",
                        onToggle = { enabled ->
                            enhancedEnabled = enabled
                            AudioGuardApp.setEnhancedModeEnabled(context, enabled)
                            AudioGuardService.getMonitor()?.setEnhancedModeEnabled(enabled)
                            scope.launch {
                                delay(300)
                                refreshState()
                            }
                        }
                    )

                    HorizontalDivider()

                    SettingsToggleRow(
                        checked = classicBluetoothSoftGuardEnabled,
                        title = "经典蓝牙保真保护（建议开启）",
                        summary = "仅影响经典蓝牙耳机。建议开启，可减少误判和锁屏时的打扰，整体体验会更稳。",
                        onToggle = { enabled ->
                            classicBluetoothSoftGuardEnabled = enabled
                            AudioGuardApp.setClassicBluetoothSoftGuardEnabled(context, enabled)
                            AudioGuardService.getMonitor()?.setClassicBluetoothSoftGuardEnabled(enabled)
                            scope.launch {
                                delay(300)
                                refreshState()
                            }
                        }
                    )

                    HorizontalDivider()

                    SettingsToggleRow(
                        checked = classicBluetoothWidebandEnabled,
                        title = "经典蓝牙更清晰通话音质（实验性）",
                        summary = "仅影响经典蓝牙耳机。持续保护期间系统有时会退到通话音质；开启后会尽量让这段音质更清晰，结束后恢复正常。",
                        onToggle = { enabled ->
                            classicBluetoothWidebandEnabled = enabled
                            AudioGuardApp.setClassicBluetoothWidebandEnabled(context, enabled)
                            AudioGuardService.getMonitor()?.setClassicBluetoothWidebandEnabled(enabled)
                            scope.launch {
                                delay(300)
                                refreshState()
                            }
                        }
                    )

                    HorizontalDivider()

                    SettingsToggleRow(
                        checked = shizukuStrategyEnabled,
                        title = "Shizuku 无障碍策略锁（Android 13–16，实验性）",
                        summary = "通过 Shizuku 直接把无障碍音频策略固定到耳机，无需通信模式保活和静音音轨，更省电、更稳。状态：$shizukuStatusSummary",
                        onToggle = { enabled ->
                            shizukuStrategyEnabled = enabled
                            AudioGuardApp.setShizukuStrategyEnabled(context, enabled)
                            AudioGuardService.getMonitor()?.setShizukuStrategyEnabled(enabled)
                            if (enabled) {
                                ShizukuStrategyController.requestPermissionIfPossible()
                            }
                            scope.launch {
                                delay(400)
                                refreshState()
                            }
                        }
                    )

                    if (shizukuNeedsPermission) {
                        OutlinedButton(
                            onClick = {
                                ShizukuStrategyController.requestPermissionIfPossible()
                                scope.launch {
                                    delay(500)
                                    refreshState()
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("请求 Shizuku 授权")
                        }
                    }
                }

                SectionSurface(
                    title = "通知与提醒",
                    subtitle = notificationSummary
                ) {
                    MergedTextBlock(verticalSpacing = 6.dp) {
                        Text(
                            "当前模式：$notificationModeLabel",
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            "常驻提示：${notificationChannelStateText(notificationsEnabled, persistentChannelBlocked)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "短提醒：${notificationChannelStateText(notificationsEnabled, alertChannelBlocked)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "想少打扰，可以关掉“读屏保护常驻提示”，保留“读屏异常短提醒”。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    HorizontalDivider()

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (!openGuardNotificationChannelSettings(
                                        context,
                                        AudioGuardService.PERSISTENT_CHANNEL_ID
                                    )
                                ) {
                                    updateActionMessage = "无法打开常驻提示通知设置，请手动前往系统设置处理"
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("打开常驻提示设置")
                        }

                        OutlinedButton(
                            onClick = {
                                if (!openGuardNotificationChannelSettings(
                                        context,
                                        AudioGuardService.ALERT_CHANNEL_ID
                                    )
                                ) {
                                    updateActionMessage = "无法打开短提醒通知设置，请手动前往系统设置处理"
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("打开短提醒设置")
                        }

                        OutlinedButton(
                            onClick = {
                                if (!openGuardNotificationSettings(context)) {
                                    updateActionMessage = "无法打开应用通知设置，请手动前往系统设置处理"
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("打开应用通知设置")
                        }
                    }
                }

                SectionSurface(
                    title = "工具与信息",
                    subtitle = toolsSubtitle
                ) {
                    OutlinedButton(
                        onClick = { showFixLogDialog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("查看保护记录")
                    }

                    if (updateDownloadState is UpdateDownloadState.Idle) {
                        OutlinedButton(
                            onClick = { launchUpdateCheck() },
                            enabled = !isCheckingUpdate,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (isCheckingUpdate) "检查更新中..." else "检查更新")
                        }
                        MergedTextBlock {
                            Text(
                                "应用启动后会自动检查更新，有新版本时会提醒。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = { showPermissionGuide = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("权限设置")
                    }

                    OutlinedButton(
                        onClick = { showAbout = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("关于本软件")
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusSummaryCard(
    serviceRunning: Boolean,
    statusTitle: String,
    statusSummary: String,
    showQuickFixAction: Boolean,
    onToggle: () -> Unit,
    onQuickFix: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = serviceRunning,
                        role = Role.Switch,
                        onValueChange = { onToggle() }
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text("保护读屏声音", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "误外放时自动收回耳机",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = serviceRunning,
                    onCheckedChange = null
                )
            }

            HorizontalDivider()

            MergedTextBlock(verticalSpacing = 6.dp) {
                Text(statusTitle, style = MaterialTheme.typography.titleLarge)
                Text(
                    statusSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (showQuickFixAction) {
                Button(
                    onClick = onQuickFix,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("立即修复")
                }
            }
        }
    }
}

@Composable
private fun MergedTextBlock(
    modifier: Modifier = Modifier,
    verticalSpacing: Dp = 4.dp,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier.semantics(mergeDescendants = true) { },
        verticalArrangement = Arrangement.spacedBy(verticalSpacing)
    ) {
        content()
    }
}

@Composable
private fun SectionSurface(
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MergedTextBlock(verticalSpacing = 2.dp) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                subtitle?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            content()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    checked: Boolean,
    title: String,
    summary: String,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onToggle
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null
        )
    }
}

private fun guardNotificationSummary(
    notificationsEnabled: Boolean,
    persistentChannelBlocked: Boolean,
    alertChannelBlocked: Boolean,
): String {
    return when {
        !notificationsEnabled ->
            "系统已关闭本应用通知，常驻提示和短提醒都不会显示。"

        !persistentChannelBlocked && !alertChannelBlocked ->
            "当前会显示常驻提示。若想更安静，可关闭常驻并保留短提醒。"

        !persistentChannelBlocked ->
            "当前只剩常驻提示。短提醒已关闭；如果再关常驻，异常时也不会提醒。"

        !alertChannelBlocked ->
            "已关闭常驻提示，当前改用短提醒。这是更省打扰的设置。"

        else ->
            "常驻提示和短提醒都已关闭，当前不会有提醒。"
    }
}

private fun guardNotificationModeLabel(
    notificationsEnabled: Boolean,
    persistentChannelBlocked: Boolean,
    alertChannelBlocked: Boolean,
): String {
    return when {
        !notificationsEnabled -> "全部静默（应用通知已关闭）"
        !persistentChannelBlocked && !alertChannelBlocked -> "常驻提示"
        !persistentChannelBlocked -> "常驻提示（短提醒已关闭）"
        !alertChannelBlocked -> "仅短提醒"
        else -> "全部静默"
    }
}

private fun notificationChannelStateText(
    notificationsEnabled: Boolean,
    channelBlocked: Boolean,
): String {
    return when {
        !notificationsEnabled -> "已被系统总开关关闭"
        channelBlocked -> "已关闭"
        else -> "已开启"
    }
}

private fun enhancedStateToText(state: EnhancedState): String {
    return when (state) {
        EnhancedState.DISABLED -> "已关闭"
        EnhancedState.WAITING_HEADSET -> "等待耳机"
        EnhancedState.ACTIVE -> "增强保护中"
        EnhancedState.CLEAR_PROBE -> "观察中"
        EnhancedState.SUSPENDED_BY_CALL -> "通话暂停"
    }
}

@Composable
private fun RelatedAppHintCard(
    hint: RelatedAppHint,
    onOpenAppDetails: (String) -> Unit,
    onOpenUsageAccessSettings: () -> Unit,
) {
    val projection = remember(hint) {
        RelatedAppHintProjectionResolver.resolve(hint)
    }
    val onClickAction: (() -> Unit)? = remember(hint, onOpenAppDetails, onOpenUsageAccessSettings) {
        when (hint.kind) {
            RelatedAppHintKind.APP -> {
                val packageName = hint.packageName
                if (packageName == null) {
                    null
                } else {
                    { onOpenAppDetails(packageName) }
                }
            }

            RelatedAppHintKind.EVENT_ONLY -> null
            RelatedAppHintKind.PERMISSION_REQUIRED -> onOpenUsageAccessSettings
        }
    }
    val cardModifier = if (onClickAction != null && projection.onClickLabel != null) {
        Modifier
            .fillMaxWidth()
            .clickable(
                role = Role.Button,
                onClickLabel = projection.onClickLabel,
                onClick = onClickAction
            )
    } else {
        Modifier.fillMaxWidth()
    }

    Surface(
        modifier = cardModifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            MergedTextBlock(
                modifier = Modifier.weight(1f),
                verticalSpacing = 4.dp
            ) {
                Text(
                    projection.title,
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    projection.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            projection.actionLabel?.let { actionLabel ->
                Text(
                    actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

private fun defaultGuardPublicProjectionInput(
    enhancedEnabled: Boolean,
): GuardPublicProjectionInput {
    return GuardPublicProjectionInput(
        status = GuardStatus.NO_HEADSET,
        enhancedState = if (enhancedEnabled) EnhancedState.WAITING_HEADSET else EnhancedState.DISABLED,
        enhancedModeEnabled = enhancedEnabled,
        headsetName = null,
        heldRouteMessage = null,
        canManuallyReleaseHeldRoute = false,
    )
}

@Composable
private fun AboutDialog(
    currentVersionName: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("关于") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("问题背景", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Android 13 起，部分应用在播放语音后可能不释放外放状态，" +
                    "导致 TalkBack 等读屏声音误切到扬声器。对依赖耳机的用户来说，这会很影响使用。"
                )

                Text("工作原理", style = MaterialTheme.typography.titleSmall)
                Text(
                    "应用会持续监听通信设备变化；当检测到读屏声音被切到内置扬声器、" +
                    "且耳机仍连接时，会尝试把声音优先拉回耳机。\n\n" +
                    "支持 USB、有线、经典蓝牙和 BLE 耳机。"
                )

                HorizontalDivider()

                Text("制作信息", style = MaterialTheme.typography.titleSmall)
                Text(
                    "本软件由平行世界plwd与 AI 编程工具共同制作\n" +
                    "测试设备：Redmi K80 至尊版\n" +
                    "当前版本：$currentVersionName"
                )

                Text("开源协议", style = MaterialTheme.typography.titleSmall)
                Text(
                    "项目基于 MIT License 开源，可自由使用和修改，但需保留版权声明。\n" +
                    "安装包已启用签名校验，未经授权的修改版本无法运行。"
                )

                HorizontalDivider()

                OutlinedButton(
                    onClick = {
                        openExternalUrl(context, "https://github.com/plwd2022/a11y-audio-guard")
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("GitHub 开源仓库")
                }

                OutlinedButton(
                    onClick = {
                        openExternalUrl(
                            context,
                            "https://qun.qq.com/universal-share/share?ac=1&authKey=sdEDI3L1gxwftS%2Faw0L%2FSZLavRZ0bNvqtz3UXYzNgRSSXgK%2FKNJZAYRxHmGKp2Pi&busi_data=eyJncm91cENvZGUiOiIxMDMxNTY2MzEwIiwidG9rZW4iOiI3OCtzMnlrbld6K3V0WUZocVdmTjRhZnFxR3J2bk1ybkJvMEFaQ3RjN1lINXo1azA0U01MSFhyaFhhVE1MS0FPIiwidWluIjoiMjg0MTkwNTI2NSJ9&data=vC3VZm0hSM3jcAOYSLpTZLieWHPLyHSNFnv90CtY_Z4je4_eE3XfSiYiz0bYXfzMQuTyRjIRLhgyfCQptV-ARg&svctype=4&tempid=h5_group_info"
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("加入交流群")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun FixLogDialog(
    fixLog: List<FixEvent>,
    timeFormat: SimpleDateFormat,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("保护记录") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (fixLog.isEmpty()) {
                    Text(
                        "暂时没有保护记录",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    for (event in fixLog) {
                        val time = timeFormat.format(Date(event.timestamp))
                        Text("$time ${event.message}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun UpdateCheckDialog(
    result: UpdateCheckResult,
    isStartingBuiltinDownload: Boolean,
    onDismiss: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onStartBuiltInDownload: (UpdateInfo) -> Unit,
) {
    val context = LocalContext.current

    when (result) {
        is UpdateCheckResult.HasUpdate -> {
            val updateInfo = result.updateInfo
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("发现新版本") },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("当前版本：${updateInfo.currentVersionName}")
                        Text("最新版本：${updateInfo.latestVersionName}")
                        Text("发布名称：${updateInfo.releaseName}")
                        Text("安装包：${updateInfo.apkFileName}")
                        Text("大小：${Formatter.formatFileSize(context, updateInfo.apkSizeBytes)}")

                        HorizontalDivider()

                        Text("更新说明", style = MaterialTheme.typography.titleSmall)
                        Text(updateInfo.releaseNotes)

                        OutlinedButton(
                            onClick = { onOpenUrl(updateInfo.releaseUrl) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("查看发布页")
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { onStartBuiltInDownload(updateInfo) },
                        enabled = !isStartingBuiltinDownload
                    ) {
                        Text(if (isStartingBuiltinDownload) "准备中..." else "内置下载")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onOpenUrl(updateInfo.apkDownloadUrl) }) {
                        Text("浏览器下载")
                    }
                }
            )
        }

        is UpdateCheckResult.UpToDate -> {
            val updateInfo = result.updateInfo
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("已是最新版本") },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("当前已是最新版本：${updateInfo.currentVersionName}")
                        Text("如需覆盖安装，可继续下载当前版本安装包。")

                        OutlinedButton(
                            onClick = { onOpenUrl(updateInfo.releaseUrl) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("查看发布页")
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { onStartBuiltInDownload(updateInfo) },
                        enabled = !isStartingBuiltinDownload
                    ) {
                        Text(if (isStartingBuiltinDownload) "准备中..." else "内置下载")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onOpenUrl(updateInfo.apkDownloadUrl) }) {
                        Text("浏览器下载")
                    }
                }
            )
        }

        UpdateCheckResult.NoNetwork -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("检查更新") },
                text = { Text("当前网络不可用，请连接网络后重试") },
                confirmButton = {
                    TextButton(onClick = onDismiss) {
                        Text("关闭")
                    }
                }
            )
        }

        is UpdateCheckResult.Error -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("检查更新失败") },
                text = { Text(result.message) },
                confirmButton = {
                    TextButton(onClick = onDismiss) {
                        Text("关闭")
                    }
                }
            )
        }
    }
}

@Composable
private fun UpdateDownloadCard(
    state: UpdateDownloadState,
    isStartingDownload: Boolean,
    onRetry: () -> Unit,
    onCancelOrClear: () -> Unit,
    onInstall: () -> Unit,
    onOpenReleasePage: (String) -> Unit,
    context: Context,
) {
    if (state is UpdateDownloadState.Idle) return

    val (title, subtitle, containerColor) = when (state) {
        is UpdateDownloadState.Pending -> Triple(
            "下载与安装",
            "正在准备下载",
            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
        )

        is UpdateDownloadState.Downloading -> Triple(
            "下载与安装",
            "正在下载更新包",
            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
        )

        is UpdateDownloadState.Completed -> Triple(
            "下载与安装",
            "安装包已准备好，可以直接安装",
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
        )

        is UpdateDownloadState.Failed -> Triple(
            "下载与安装",
            "下载失败，可重试或改用浏览器",
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
        )

        UpdateDownloadState.Idle -> return
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = containerColor
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MergedTextBlock(verticalSpacing = 2.dp) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider()

            when (state) {
                is UpdateDownloadState.Pending -> {
                    MergedTextBlock(verticalSpacing = 6.dp) {
                        Text("准备下载 ${state.updateInfo.latestVersionName}", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "下载任务已创建，通常很快就会开始。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = onCancelOrClear,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("取消下载")
                    }
                }

                is UpdateDownloadState.Downloading -> {
                    val percent = (state.progress * 100).toInt().coerceIn(0, 100)
                    MergedTextBlock(verticalSpacing = 6.dp) {
                        Text(
                            "正在下载 ${state.updateInfo.latestVersionName}",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            "${formatSize(context, state.downloadedBytes)} / ${formatSizeOrUnknown(context, state.totalBytes)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            "进度：$percent%  速度：${formatSpeed(context, state.speedBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    LinearProgressIndicator(
                        progress = { state.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = onCancelOrClear,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("取消下载")
                    }
                }

                is UpdateDownloadState.Completed -> {
                    MergedTextBlock(verticalSpacing = 6.dp) {
                        Text("更新包已下载", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "版本：${state.updateInfo.latestVersionName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "安装包：${state.updateInfo.apkFileName}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            "大小：${Formatter.formatFileSize(context, state.updateInfo.apkSizeBytes)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            "安装完成后会自动清理旧安装包。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = onInstall,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("立即安装")
                    }
                    OutlinedButton(
                        onClick = { onOpenReleasePage(state.updateInfo.releaseUrl) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("查看发布页")
                    }
                    OutlinedButton(
                        onClick = onCancelOrClear,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("删除安装包")
                    }
                }

                is UpdateDownloadState.Failed -> {
                    MergedTextBlock(verticalSpacing = 6.dp) {
                        Text("更新下载失败", style = MaterialTheme.typography.titleMedium)
                        state.updateInfo?.let { updateInfo ->
                            Text(
                                "版本：${updateInfo.latestVersionName}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            state.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = onRetry,
                        enabled = !isStartingDownload,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (isStartingDownload) "准备中..." else "重试下载")
                    }
                    state.updateInfo?.let { updateInfo ->
                        OutlinedButton(
                            onClick = { onOpenReleasePage(updateInfo.apkDownloadUrl) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("浏览器下载")
                        }
                    }
                    OutlinedButton(
                        onClick = onCancelOrClear,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("清除记录")
                    }
                }

                UpdateDownloadState.Idle -> Unit
            }
        }
    }
}

private fun openExternalUrl(context: Context, url: String): Boolean {
    return try {
        val chooserIntent = Intent.createChooser(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)),
            "选择浏览器"
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooserIntent)
        true
    } catch (_: Exception) {
        false
    }
}

private fun openGuardNotificationSettings(context: Context): Boolean {
    val appIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    val appDetailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.parse("package:${context.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    return try {
        context.startActivity(appIntent)
        true
    } catch (_: Exception) {
        try {
            context.startActivity(appDetailsIntent)
            true
        } catch (_: Exception) {
            false
        }
    }
}

private fun openGuardNotificationChannelSettings(
    context: Context,
    channelId: String,
): Boolean {
    val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    return try {
        context.startActivity(channelIntent)
        true
    } catch (_: Exception) {
        openGuardNotificationSettings(context)
    }
}

private fun openApplicationDetails(context: Context, packageName: String): Boolean {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.parse("package:$packageName")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }
}

private fun openUsageAccessSettings(context: Context): Boolean {
    return try {
        context.startActivity(UsageAccessPermissionResolver.createSettingsIntent())
        true
    } catch (_: Exception) {
        false
    }
}

private fun getInstalledVersionName(context: Context): String {
    return try {
        val packageInfo = context.packageManager.getPackageInfo(
            context.packageName,
            0
        )
        packageInfo.versionName?.ifBlank { "未知版本" } ?: "未知版本"
    } catch (_: Exception) {
        "未知版本"
    }
}

private fun formatSize(context: Context, bytes: Long): String {
    return Formatter.formatFileSize(context, bytes.coerceAtLeast(0L))
}

private fun formatSizeOrUnknown(context: Context, bytes: Long): String {
    return if (bytes > 0L) {
        Formatter.formatFileSize(context, bytes)
    } else {
        "未知大小"
    }
}

private fun formatSpeed(context: Context, bytesPerSecond: Long): String {
    return if (bytesPerSecond > 0L) {
        "${Formatter.formatFileSize(context, bytesPerSecond)}/s"
    } else {
        "计算中"
    }
}
