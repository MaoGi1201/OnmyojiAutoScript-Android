// OASX primary_navigation_shell.dart & appbar.dart adapted for Android.
package com.oas.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.app.Activity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import android.content.res.Configuration
import android.content.pm.ActivityInfo
import com.oas.android.R
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OasAppScreen(controller: OasController) {
    var destination by rememberSaveable { mutableIntStateOf(0) }
    var homeTab by rememberSaveable { mutableIntStateOf(1) }
    var workspaceTask by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var deviceSheet by rememberSaveable { mutableStateOf(false) }
    var info by remember { mutableStateOf<Pair<String, String>?>(null) }

    OasTheme(controller.appearance) {
        val dark = controller.appearance == "dark" || controller.appearance == "system" && isSystemInDarkTheme()
        SideEffect { controller.updateSystemBars(dark) }
        LaunchedEffect(controller) {
            var tick = 0
            while(true) {
                controller.sync()
                if(controller.active && tick % 4 == 0) controller.refresh()
                tick++
                delay(500)
            }
        }
        BackHandler(enabled = editing != null || workspaceTask != null || destination != 0) {
            when {
                editing != null -> editing = null
                workspaceTask != null -> workspaceTask = null
                else -> destination = 0
            }
        }
        fun editStandalone(id: String) { controller.loadEditor(id); editing = id }
        fun editInWorkspace(id: String) {
            if(id == "GlobalGame" || id == "Script") editStandalone(id)
            else { controller.loadEditor(id); workspaceTask = id }
        }

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if(editing != null) {
                TaskEditor(controller, editing!!, onBack = { editing = null })
            } else BoxWithConstraints(Modifier.fillMaxSize()) {
                // Navigation rail keeps the OASX 626dp breakpoint (80 + 170 + 16 + 360).
                val railWide = maxWidth >= 626.dp
                // Three-column workbench needs OASX 0.3.25's 900dp; below that it uses page tabs.
                val workbenchWide = maxWidth >= 900.dp
                // Landscape on the 画面 tab goes edge-to-edge: the phone is being used as a
                // handheld screen for the virtual display, so app chrome only steals pixels.
                val immersive = destination == 1 &&
                        LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
                // Hide the status bar only in immersive 画面: leaving it visible would sit on top
                // of the preview after the scaffold padding is removed.
                val view = LocalView.current
                val hostActivity = view.context as? Activity
                // Only 画面 may rotate, and only when the user actually turns the phone
                // (SENSOR follows gravity). Every other tab stays portrait, and vertical holding
                // keeps the screen vertical - this adds the capability, it does not force it.
                LaunchedEffect(destination) {
                    hostActivity?.requestedOrientation =
                        if(destination == 1) ActivityInfo.SCREEN_ORIENTATION_SENSOR
                        else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
                LaunchedEffect(immersive) {
                    val window = hostActivity?.window ?: return@LaunchedEffect
                    val bars = WindowCompat.getInsetsController(window, view)
                    if (immersive) {
                        bars.hide(WindowInsetsCompat.Type.statusBars())
                        bars.systemBarsBehavior =
                            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    } else {
                        bars.show(WindowInsetsCompat.Type.statusBars())
                    }
                }
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    topBar = {
                        if(!immersive) TopAppBar(
                            title = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Image(painterResource(R.drawable.oasx_logo), "OASA", Modifier.size(30.dp).clip(RoundedCornerShape(6.dp)))
                                    Spacer(Modifier.width(14.dp))
                                    Text(
                                        when(destination) {
                                            0 -> "OASA / 主页"
                                            1 -> "OASA / 画面"
                                            else -> "OASA / 设置"
                                        },
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                        )
                    },
                    bottomBar = { if(!railWide && !immersive) AppBottomNavigation(destination) { destination = it } }
                ) { padding ->
                    // Immersive 画面 swallows the scaffold padding too, otherwise the preview
                    // keeps a gutter around it and the point of the mode is lost.
                    Row(Modifier.fillMaxSize().padding(if(immersive) PaddingValues(0.dp) else padding)) {
                        if(railWide && !immersive) {
                            AppNavigationRail(destination) { destination = it }
                            VerticalDivider()
                        }
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            when(destination) {
                                0 -> HomeWorkbench(
                                    controller = controller,
                                    wide = workbenchWide,
                                    tab = homeTab,
                                    onTab = { homeTab = it; workspaceTask = null },
                                    activeTask = workspaceTask,
                                    onCloseTask = { workspaceTask = null },
                                    onDevice = { deviceSheet = true },
                                    onEdit = ::editInWorkspace
                                )
                                1 -> ScreenDestination(controller, onDevice = { deviceSheet = true })
                                else -> SettingsScreen(
                                    controller,
                                    onDevice = { deviceSheet = true },
                                    onEdit = ::editStandalone,
                                    onInfo = { title, content -> info = title to content }
                                )
                            }
                        }
                    }
                }
            }
            if(deviceSheet) DeviceSheet(controller) { deviceSheet = false }
            info?.let { (title, content) ->
                AlertDialog(
                    onDismissRequest = { info = null },
                    title = { Text(title) },
                    text = { SelectionContainer { LazyColumn { item { Text(content, style = MaterialTheme.typography.bodyMedium) } } } },
                    confirmButton = { TextButton(onClick = { info = null }) { Text("关闭") } }
                )
            }
        }
    }
}
