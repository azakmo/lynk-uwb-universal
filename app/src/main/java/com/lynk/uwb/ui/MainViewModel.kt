package com.lynk.uwb.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lynk.uwb.data.AppPreferences
import com.lynk.uwb.data.CrashLog
import com.lynk.uwb.data.EventSource
import com.lynk.uwb.data.KeyAction
import com.lynk.uwb.data.LogSource
import com.lynk.uwb.data.LynkConfig
import com.lynk.uwb.data.LynkRepository
import com.lynk.uwb.data.NotifyStyle
import com.lynk.uwb.data.PauseTarget
import com.lynk.uwb.data.RssiSample
import com.lynk.uwb.data.ThemeMode
import com.lynk.uwb.data.SystemSnapshot
import com.lynk.uwb.system.LynkWidgetUpdater
import com.lynk.uwb.system.NotificationHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

data class MainUiState(
    val snapshot: SystemSnapshot = SystemSnapshot(),
    val isLoading: Boolean = true,
    val isBusy: Boolean = false,
    val toastMessage: String? = null,
    val selectedLogSource: LogSource = LogSource.AUTOKEY,
    val logContent: String = "",
    val logLoading: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val notifyStyle: NotifyStyle = NotifyStyle.BANNER_SILENT,
    val healthAlertEnabled: Boolean = true,
    val notifyOnManual: Boolean = true,
    val lastCrash: String? = null,
    val rssiSamples: List<RssiSample> = emptyList(),
    val rssiStreaming: Boolean = false,
    val guideDismissed: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = AppPreferences(application)
    private val _uiState = MutableStateFlow(
        MainUiState(
            themeMode = prefs.themeMode,
            notifyStyle = prefs.notifyStyle,
            healthAlertEnabled = prefs.healthAlertEnabled,
            notifyOnManual = prefs.notifyOnManual,
            lastCrash = CrashLog.read(application),
            guideDismissed = prefs.guideDismissed
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var rssiJob: Job? = null

    /** 单调递增的刷新请求号：只有最新请求可以落地，旧快照绝不覆盖新状态（P1-24）。 */
    private val refreshRequestSeq = AtomicLong(0)
    private val refreshAppliedSeq = AtomicLong(0)

    init {
        refresh()
    }

    fun refresh() {
        val requestId = refreshRequestSeq.incrementAndGet()
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val snap = LynkRepository.fetchSnapshot()
            if (requestId != refreshRequestSeq.get()) return@launch
            if (requestId <= refreshAppliedSeq.get()) return@launch
            refreshAppliedSeq.set(requestId)
            _uiState.update { it.copy(snapshot = snap, isLoading = false) }
            if (snap.errorMessage == null) {
                LynkWidgetUpdater.refreshAll(getApplication(), snap)
            }
        }
    }

    /** 临时暂停自动控车：minutes == 0 立即解除。 */
    fun setTempPause(minutes: Int) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = LynkRepository.setTempPause(minutes)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    toastMessage = res.fold(
                        onSuccess = {
                            if (minutes <= 0) "已解除临时暂停，自动控车立即恢复"
                            else "已临时暂停自动控车 ${formatPause(minutes)}"
                        },
                        onFailure = { e -> "临时暂停失败：${e.message}" }
                    )
                )
            }
            refresh()
        }
    }

    /** 观察模式：只记录不控车。 */
    fun setObserveOnlyMode(enabled: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = LynkRepository.setObserveOnlyMode(enabled)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    toastMessage = res.fold(
                        onSuccess = { if (enabled) "已进入观察模式：只记录，不控车" else "已退出观察模式，自动控车恢复" },
                        onFailure = { e -> "切换观察模式失败：${e.message}" }
                    )
                )
            }
            refresh()
        }
    }

    private fun formatPause(minutes: Int): String = when {
        minutes % 60 == 0 -> "${minutes / 60} 小时"
        else -> "$minutes 分钟"
    }

    fun sendManualControl(unlock: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = LynkRepository.sendManualControl(unlock)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    toastMessage = res.fold(
                        onSuccess = { msg -> msg },
                        onFailure = { e -> "操作失败：${e.message}" }
                    )
                )
            }
            refresh()
        }
    }

    fun togglePause(target: PauseTarget, paused: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = LynkRepository.setPaused(target, paused)
            val label = if (paused) "已暂停 ${target.label}" else "已恢复 ${target.label}"
            _uiState.update {
                it.copy(
                    isBusy = false,
                    toastMessage = if (res.isSuccess) label else "切换失败：${res.exceptionOrNull()?.message}"
                )
            }
            refresh()
        }
    }

    fun repairServices() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = LynkRepository.repairServices()
            _uiState.update {
                it.copy(
                    isBusy = false,
                    toastMessage = res.fold(
                        onSuccess = { it },
                        onFailure = { e -> "修复失败：${e.message}" }
                    )
                )
            }
            refresh()
        }
    }

    fun saveConfig(config: LynkConfig) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = LynkRepository.saveConfig(config)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    toastMessage = if (res.isSuccess) "配置已原子写入并递增 .config_seq，即时生效" else "保存失败：${res.exceptionOrNull()?.message}"
                )
            }
            refresh()
        }
    }

    fun saveHomeSsids(ssids: List<String>) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = LynkRepository.saveHomeSsids(ssids)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    toastMessage = if (res.isSuccess) "在家 Wi-Fi 白名单已更新" else "保存失败：${res.exceptionOrNull()?.message}"
                )
            }
            refresh()
        }
    }

    fun loadLog(source: LogSource) {
        viewModelScope.launch {
            _uiState.update { it.copy(selectedLogSource = source, logLoading = true) }
            val content = LynkRepository.readLog(source)
            _uiState.update { it.copy(logContent = content, logLoading = false) }
        }
    }

    fun copyDiagnostic() {
        viewModelScope.launch {
            val report = LynkRepository.buildDiagnosticReport()
            copyToClipboard("领克uwb 诊断报告", report)
            _uiState.update { it.copy(toastMessage = "已复制诊断报告到剪贴板") }
        }
    }

    /** 重新运行模块 probe.sh 并刷新 probe.json。 */
    fun refreshDeviceProbe() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = LynkRepository.refreshDeviceProbe()
            _uiState.update {
                it.copy(
                    isBusy = false,
                    toastMessage = res.fold(
                        onSuccess = { info ->
                            "设备环境已刷新：${info.romFamily.uppercase()} / ${info.rootType} / " +
                                (if (info.isColorOsAdapter) "ColorOS 满血" else "AOSP 通用")
                        },
                        onFailure = { e -> "重新探测失败：${e.message}" }
                    )
                )
            }
            refresh()
        }
    }

    /** 导出脱敏诊断报告到 Download，并复制全文到剪贴板。 */
    fun exportDiagnostic() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = LynkRepository.exportDiagnosticReport()
            _uiState.update {
                it.copy(
                    isBusy = false,
                    toastMessage = res.fold(
                        onSuccess = { (path, report) ->
                            copyToClipboard("领克uwb 脱敏诊断报告", report)
                            "报告已保存：$path，并已复制到剪贴板"
                        },
                        onFailure = { e -> "导出失败：${e.message}" }
                    )
                )
            }
        }
    }

    /** 打开领克 App 的系统应用详情页，方便手动设置自启动 / 省电白名单。 */
    fun openLynkKeepAliveSettings() {
        val ctx = getApplication<Application>()
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:com.lynkco.customer")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { ctx.startActivity(intent) }.isSuccess
        _uiState.update {
            it.copy(
                toastMessage = if (ok) {
                    "已打开领克 App 系统设置，请将省电策略设为「不限制」"
                } else {
                    "未找到领克 App，可能尚未安装 com.lynkco.customer"
                }
            )
        }
    }

    fun copyLastCrash() {
        val text = _uiState.value.lastCrash ?: return
        copyToClipboard("领克uwb 异常日志", text)
        _uiState.update { it.copy(toastMessage = "已复制异常堆栈") }
    }

    fun clearLastCrash() {
        CrashLog.clear(getApplication())
        _uiState.update { it.copy(lastCrash = null, toastMessage = "已清除上次异常记录") }
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.themeMode = mode
        _uiState.update { it.copy(themeMode = mode, toastMessage = "外观已切换：${mode.label}") }
    }

    /** 顶栏快捷切换：按当前实际呈现的反色目标切到明确的白/黑，避免与「跟随系统」互相打转。 */
    fun toggleTheme(currentlyDark: Boolean) {
        setThemeMode(if (currentlyDark) ThemeMode.LIGHT else ThemeMode.DARK)
    }

    fun setNotifyStyle(style: NotifyStyle) {
        prefs.notifyStyle = style
        _uiState.update { it.copy(notifyStyle = style, toastMessage = "通知模式已切换：${style.label}") }
    }

    fun setHealthAlertEnabled(enabled: Boolean) {
        prefs.healthAlertEnabled = enabled
        _uiState.update { it.copy(healthAlertEnabled = enabled) }
    }

    fun setNotifyOnManual(enabled: Boolean) {
        prefs.notifyOnManual = enabled
        _uiState.update { it.copy(notifyOnManual = enabled) }
    }

    fun setGuideDismissed(dismissed: Boolean) {
        prefs.guideDismissed = dismissed
        _uiState.update { it.copy(guideDismissed = dismissed) }
    }

    fun sendTestNotification(source: EventSource) {
        NotificationHelper.showKeyEventNotification(
            context = getApplication(),
            source = source,
            action = KeyAction.UNLOCK,
            rssi = if (source == EventSource.UWB) -76 else null,
            posture = if (source == EventSource.UWB) "screen_off" else null,
            retry = false,
            tsSec = System.currentTimeMillis() / 1000L
        )
        _uiState.update { it.copy(toastMessage = "已发送 ${source.label} 测试通知") }
    }

    fun startRssiStream() {
        if (rssiJob?.isActive == true) return
        _uiState.update { it.copy(rssiStreaming = true) }
        rssiJob = viewModelScope.launch {
            LynkRepository.observeLiveRssi().collect { sample ->
                _uiState.update { state ->
                    val next = (state.rssiSamples + sample).takeLast(60)
                    state.copy(rssiSamples = next)
                }
            }
        }
    }

    fun stopRssiStream() {
        rssiJob?.cancel()
        rssiJob = null
        _uiState.update { it.copy(rssiStreaming = false) }
    }

    fun clearRssiSamples() {
        _uiState.update { it.copy(rssiSamples = emptyList()) }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getApplication<Application>().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    override fun onCleared() {
        super.onCleared()
        stopRssiStream()
    }
}
