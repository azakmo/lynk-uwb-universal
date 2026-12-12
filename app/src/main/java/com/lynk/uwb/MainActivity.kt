package com.lynk.uwb

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.lynk.uwb.ui.MainScreen
import com.lynk.uwb.ui.MainViewModel
import com.lynk.uwb.ui.theme.LynkUwbTheme
import com.lynk.uwb.ui.theme.resolveLynkDark

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val openTabState = mutableIntStateOf(0)

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 授权结果自动生效 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        openTabState.intValue = intent?.getIntExtra("open_tab", 0) ?: 0
        requestNotificationPermissionIfNeeded()

        setContent {
            val state by viewModel.uiState.collectAsState()
            val dark = resolveLynkDark(state.themeMode)

            // 黑白主题切换时同步系统栏图标明暗（浅色主题需要深色图标）
            val view = LocalView.current
            LaunchedEffect(dark) {
                val window = (view.context as? Activity)?.window ?: return@LaunchedEffect
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }

            LynkUwbTheme(mode = state.themeMode) {
                MainScreen(
                    viewModel = viewModel,
                    initialTab = openTabState.intValue
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val tab = intent.getIntExtra("open_tab", -1)
        if (tab in 0..2) {
            openTabState.intValue = tab
        }
        viewModel.refresh()
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                runCatching {
                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }
}
