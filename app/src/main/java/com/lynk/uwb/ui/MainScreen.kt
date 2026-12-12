package com.lynk.uwb.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynk.uwb.ui.theme.AuroraBackground
import com.lynk.uwb.ui.theme.LynkColors
import com.lynk.uwb.ui.theme.resolveLynkDark
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource

private data class NavTab(val label: String, val icon: ImageVector)

@Composable
fun MainScreen(viewModel: MainViewModel, initialTab: Int = 0) {
    val state by viewModel.uiState.collectAsState()
    var currentTab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 2)) }
    var showRadar by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val hazeState = remember { HazeState() }
    val isDark = resolveLynkDark(state.themeMode)

    LaunchedEffect(state.toastMessage) {
        val message = state.toastMessage
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            viewModel.clearToast()
        }
    }

    val statusPadding = WindowInsets.statusBars.asPaddingValues()
    val navPadding = WindowInsets.navigationBars.asPaddingValues()

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(state = hazeState),
        ) {
            AuroraBackground()
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = statusPadding.calculateTopPadding()),
            ) {
                if (showRadar) {
                    RssiRadarScreen(
                        state = state,
                        onStart = viewModel::startRssiStream,
                        onStop = viewModel::stopRssiStream,
                        onClear = viewModel::clearRssiSamples,
                        onBack = { showRadar = false },
                    )
                } else {
                    when (currentTab) {
                        0 -> StatusScreen(
                            state = state,
                            onRefresh = viewModel::refresh,
                            onManualUnlock = { viewModel.sendManualControl(true) },
                            onManualLock = { viewModel.sendManualControl(false) },
                            onTogglePause = viewModel::togglePause,
                            onRepair = viewModel::repairServices,
                            onOpenRadar = { showRadar = true },
                            isDark = isDark,
                            onToggleTheme = { viewModel.toggleTheme(isDark) },
                            bottomPadding = navPadding,
                            onOpenLynkSettings = viewModel::openLynkKeepAliveSettings,
                            onSetTempPause = viewModel::setTempPause,
                            onSetObserveMode = viewModel::setObserveOnlyMode,
                            onOpenSettings = { currentTab = 2 },
                            onSetGuideDismissed = viewModel::setGuideDismissed,
                        )
                        1 -> HistoryScreen(state, viewModel::refresh, navPadding)
                        else -> SettingsScreen(
                            state = state,
                            onTogglePause = viewModel::togglePause,
                            onSaveConfig = viewModel::saveConfig,
                            onSaveSsids = viewModel::saveHomeSsids,
                            onSetNotifyStyle = viewModel::setNotifyStyle,
                            onSetHealthAlert = viewModel::setHealthAlertEnabled,
                            onSetNotifyManual = viewModel::setNotifyOnManual,
                            onTestNotify = viewModel::sendTestNotification,
                            onLoadLog = viewModel::loadLog,
                            onCopyDiagnostic = viewModel::copyDiagnostic,
                            onCopyCrash = viewModel::copyLastCrash,
                            onClearCrash = viewModel::clearLastCrash,
                            themeMode = state.themeMode,
                            onSetThemeMode = viewModel::setThemeMode,
                            bottomPadding = navPadding,
                            onRefreshProbe = viewModel::refreshDeviceProbe,
                            onExportDiagnostic = viewModel::exportDiagnostic,
                            onOpenLynkSettings = viewModel::openLynkKeepAliveSettings,
                            onShowGuide = {
                                viewModel.setGuideDismissed(false)
                                currentTab = 0
                            },
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = navPadding.calculateBottomPadding() + 88.dp),
        ) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = LynkColors.Surface3,
                contentColor = LynkColors.TextPrimary,
                shape = RoundedCornerShape(14.dp),
            )
        }

        if (!showRadar) {
            BottomNavBar(
                selected = currentTab,
                isDark = isDark,
                hazeState = hazeState,
                onSelect = { currentTab = it },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun BottomNavBar(
    selected: Int,
    isDark: Boolean,
    hazeState: HazeState,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tabs = listOf(
        NavTab("状态", Icons.Outlined.Shield),
        NavTab("历史", Icons.Outlined.History),
        NavTab("设置", Icons.Outlined.Tune),
    )

    val dockShape = RoundedCornerShape(28.dp)
    val pillShape = RoundedCornerShape(23.dp)

    val hazeStyle = remember(isDark) {
        if (isDark) {
            HazeStyle(
                backgroundColor = Color(0xFF1A1C22),
                tints = listOf(HazeTint(Color.White.copy(alpha = 0.16f))),
                blurRadius = 26.dp,
                noiseFactor = 0.06f,
            )
        } else {
            HazeStyle(
                backgroundColor = Color(0xFFF6F8FC),
                tints = listOf(HazeTint(Color.White.copy(alpha = 0.62f))),
                blurRadius = 24.dp,
                noiseFactor = 0.04f,
            )
        }
    }

    val dockFillBrush = remember(isDark) {
        if (isDark) {
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.22f),
                    Color(0xFFF2F5FA).copy(alpha = 0.12f),
                ),
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.72f),
                    Color(0xFFF4F7FC).copy(alpha = 0.54f),
                ),
            )
        }
    }

    val dockBorderBrush = remember(isDark) {
        if (isDark) {
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.44f),
                    Color.White.copy(alpha = 0.15f),
                ),
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.96f),
                    Color(0xFF0F172A).copy(alpha = 0.09f),
                ),
            )
        }
    }

    val activePillBrush = remember(isDark) {
        if (isDark) {
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.92f),
                    Color(0xFFF2F5FC).copy(alpha = 0.80f),
                ),
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.96f),
                    Color.White.copy(alpha = 0.80f),
                ),
            )
        }
    }

    val activePillBorder = if (isDark) Color.White.copy(alpha = 0.95f) else Color.White

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .shadow(
                    elevation = if (isDark) 18.dp else 12.dp,
                    shape = dockShape,
                    ambientColor = Color.Black.copy(alpha = if (isDark) 0.55f else 0.14f),
                    spotColor = Color.Black.copy(alpha = if (isDark) 0.65f else 0.16f),
                )
                .clip(dockShape)
                .hazeEffect(state = hazeState, style = hazeStyle)
                .background(dockFillBrush)
                .border(1.dp, dockBorderBrush, dockShape)
                .padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { index, tab ->
                val active = selected == index
                val targetTint = when {
                    active -> Color(0xFF111114)
                    isDark -> Color.White.copy(alpha = 0.74f)
                    else -> Color(0xFF111114).copy(alpha = 0.52f)
                }
                val tint by animateColorAsState(
                    targetValue = targetTint,
                    animationSpec = tween(durationMillis = 180),
                    label = "navTint_$index",
                )
                val interactionSource = remember { MutableInteractionSource() }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(pillShape)
                        .then(
                            if (active) {
                                Modifier
                                    .background(activePillBrush)
                                    .border(1.dp, activePillBorder, pillShape)
                            } else {
                                Modifier
                            }
                        )
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                        ) { onSelect(index) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        tint = tint,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = tab.label,
                        color = tint,
                        fontSize = 12.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}
