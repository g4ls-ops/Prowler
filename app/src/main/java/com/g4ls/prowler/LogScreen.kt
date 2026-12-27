package com.g4ls.prowler

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What to do in the guided test, for how many seconds. The first word of each is the mark in the file. */
private val STEPS = listOf("Stand still" to 20, "Walk normally" to 25, "Stand still" to 15, "Walk fast" to 25, "Stand still" to 25)

@Composable
fun LogScreen(s: UiState) {
    val view = LocalView.current
    val context = LocalContext.current
    var step by remember { mutableIntStateOf(-1) } // -1 = not in the guided test
    var left by remember { mutableIntStateOf(0) }
    var free by remember { mutableStateOf(false) }
    var file by remember { mutableStateOf<File?>(null) }
    val busy = step >= 0 || free

    suspend fun finish() { file = withContext(Dispatchers.IO) { Trail.finish(context.applicationContext, Link.store) } }

    DisposableEffect(busy) { view.keepScreenOn = busy; onDispose { view.keepScreenOn = false } }
    LaunchedEffect(busy) { if (busy) while (true) { Link.pollSpectrum(); delay(700) } }
    DisposableEffect(Unit) { onDispose { if (Trail.recording) s.scope.launch(Dispatchers.IO) { Trail.finish(context.applicationContext, Link.store) } } }

    LaunchedEffect(step >= 0) {
        if (step < 0) return@LaunchedEffect
        Trail.start()
        try {
            for ((i, st) in STEPS.withIndex()) {
                step = i
                Trail.mark(st.first)
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                for (k in st.second downTo 1) { left = k; delay(1000) }
            }
            finish()
            step = -1
        } catch (e: CancellationException) { step = -1; throw e }
    }

    SubPage("Debug log", onBack = { s.log = false }, sub = "Records what the sensor measures") {
        item {
            Panel {
                val st = Link.status
                if (step >= 0) {
                    Text(t(STEPS[step].first), color = AccentText, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                    Text("$left " + t("s"), color = Text1, fontSize = 22.sp, style = Num)
                    Spacer(Modifier.height(8.dp))
                    STEPS.getOrNull(step + 1)?.let { Text(t("Next") + ": " + t(it.first), color = Text3, fontSize = 14.sp) }
                } else {
                    Text(t(if (free) "Recording" else if (st == null) "No live view" else "Guided test"), color = if (free) AccentText else Text1, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text(t(when {
                        free -> "Do what goes wrong, then stop."
                        st == null -> "The sensor is out of reach. The log still holds why."
                        else -> "Almost two minutes. Take the phone along, walk between router and sensor, and do what the screen says. The phone buzzes at every change."
                    }), color = Text2, fontSize = 14.sp, lineHeight = 19.sp)
                }
                if (st != null && busy) {
                    Spacer(Modifier.height(10.dp))
                    Text(t("Sensor says") + ": " + t(st.activity.label) + if (st.speed > 0) ", ${st.speed} cm/s" else "", color = Text2, fontSize = 14.sp)
                    if (st.old) Text(t("New firmware needed"), color = Amber, fontSize = 14.sp)
                }
                Spacer(Modifier.height(14.dp))
                if (busy) PrimaryButton(t("Stop"), Modifier.fillMaxWidth(), Icons.Rounded.Stop) { step = -1; free = false; s.scope.launch { finish() } }
                else {
                    if (st != null) {
                        PrimaryButton(t("Start guided test"), Modifier.fillMaxWidth(), Icons.Rounded.PlayArrow) { file = null; step = 0 }
                        Spacer(Modifier.height(8.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (st != null) ToggleChip(t("Record freely"), false) { file = null; Trail.start(); free = true }
                        else ToggleChip(t("Make a log now"), false) { Trail.start(); s.scope.launch { finish() } }
                    }
                }
            }
        }
        file?.takeIf { !busy }?.let { f ->
            item {
                Spacer(Modifier.height(8.dp))
                Panel {
                    Text(t("Log ready"), color = Text1, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(f.name + ", ${(f.length() + 1023) / 1024} KB", color = Text2, fontSize = 13.sp, style = Num)
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton(t("Share"), Modifier.fillMaxWidth(), Icons.Rounded.Share) { s.host.share(f) }
                }
            }
        }
        item { Caption("The file holds signal readings, versions, room size and errors. It does not hold the key, the bot, the name of your Wi-Fi or addresses. Nothing is sent until you share it.") }
    }
}
