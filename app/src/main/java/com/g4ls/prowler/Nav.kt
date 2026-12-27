package com.g4ls.prowler

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home), HISTORY("History", Icons.Rounded.BarChart),
    SENSOR("Sensor", Icons.Rounded.Sensors), SETTINGS("Settings", Icons.Rounded.Tune)
}

data class SheetModel(val title: String, val sub: String, val primary: String, val onPrimary: () -> Unit)

class UiState(val scope: CoroutineScope, val host: Host) {
    var tab by mutableStateOf(Tab.HOME)
    var setup by mutableStateOf(false)
    var space by mutableStateOf(false)
    var log by mutableStateOf(false)
    var toast by mutableStateOf("")
    var sheet by mutableStateOf<SheetModel?>(null)

    /** Sends a command and says what happened. */
    fun send(done: String, cmd: String, vararg args: Pair<String, Int>) {
        scope.launch { toast = if (Link.command(cmd, *args)) done else "The sensor did not answer" }
    }
}

@Composable
fun ProwlerApp(host: Host) {
    val scope = rememberCoroutineScope()
    val s = remember { UiState(scope, host) }
    // Live while the app is on the screen
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { delay(if (Link.poll() != null) 900 else 3000) }
        }
    }
    LaunchedEffect(s.toast) { if (s.toast.isNotEmpty()) { delay(1500L + s.toast.length * 45L); s.toast = "" } }
    BackHandler(s.sheet != null || (s.setup && Link.paired) || s.space || s.log || s.tab != Tab.HOME) {
        when { s.sheet != null -> s.sheet = null; s.setup -> s.setup = false; s.space -> s.space = false; s.log -> s.log = false; else -> s.tab = Tab.HOME }
    }

    Box(Modifier.fillMaxSize().background(Bg)) {
        Ambient(color = if (Link.status?.motion == true) Accent else Accent.copy(alpha = 0.6f))
        if (s.setup || !Link.paired) SetupScreen(s)
        else if (s.space) SpaceScreen(s)
        else if (s.log) LogScreen(s)
        else Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                Crossfade(s.tab, animationSpec = if (LocalAnimations.current) tween(180) else snap(), label = "tab") { tab ->
                    when (tab) {
                        Tab.HOME -> HomeScreen(s)
                        Tab.HISTORY -> HistoryScreen()
                        Tab.SENSOR -> SensorScreen(s)
                        Tab.SETTINGS -> SettingsScreen(s)
                    }
                }
            }
            BottomBar(s)
        }
        s.sheet?.let { m ->
            Sheet(m.title, m.sub, onDismiss = { s.sheet = null }) {
                Spacer(Modifier.height(6.dp))
                PrimaryButton(m.primary, Modifier.fillMaxWidth()) { s.sheet = null; m.onPrimary() }
                SheetRow("Cancel") { s.sheet = null }
            }
        }
        if (s.toast.isNotEmpty()) Box(Modifier.fillMaxSize().navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 84.dp), contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.clip(RoundedCornerShape(14.dp)).background(ToastBg).clickable { s.toast = "" }.padding(horizontal = 16.dp, vertical = 11.dp)) {
                Text(t(s.toast), color = Text1, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun BottomBar(s: UiState) {
    Row(Modifier.fillMaxWidth().background(NavBg).navigationBarsPadding().height(62.dp).padding(horizontal = 8.dp)) {
        for (tb in Tab.entries) {
            val on = s.tab == tb
            Column(
                Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(12.dp))
                    .clickable(remember { MutableInteractionSource() }, indication = null) { s.tab = tb },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
            ) {
                Box(Modifier.clip(RoundedCornerShape(50)).background(if (on) Accent.copy(alpha = 0.15f) else Color.Transparent).padding(horizontal = 18.dp, vertical = 4.dp)) {
                    Icon(tb.icon, contentDescription = null, tint = if (on) AccentText else Text2, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.height(3.dp))
                Text(t(tb.label), color = if (on) Text1 else Text2, fontSize = 11.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}
