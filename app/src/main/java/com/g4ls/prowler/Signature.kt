package com.g4ls.prowler

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.random.Random

/** The footer at the foot of Settings, as in Watcher and Tracer: a decrypting pixel wordmark signed "by g4ls". */
@Composable
fun BrandSignature(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(top = 30.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(t("Talks only to your own sensor on your Wi-Fi."),
            color = Text3, fontSize = 11.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Wordmark()
        Spacer(Modifier.height(6.dp))
        Text("Version ${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}", color = Text3, fontSize = 11.sp, style = Num)
        Spacer(Modifier.height(4.dp))
        Text("© 2026 g4ls corp. All rights reserved.", color = Text3, fontSize = 11.sp)
    }
}

/** PROWLER in red pixels: decrypts every ~6 s with a faint glitch, signed "by g4ls". Still when animations are off. */
@Composable
private fun Wordmark() {
    val word = "PROWLER"
    var shown by remember { mutableStateOf(word) }
    var glitch by remember { mutableIntStateOf(0) }
    val animate = LocalAnimations.current
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        val glyphs = "#%&*01<>/=+?ABCDEFGHKMNPRSTXZ"
        while (true) {
            for (step in 0..17) {
                val lock = (step / 2.4f).toInt()
                shown = word.mapIndexed { i, ch -> if (i < lock) ch else glyphs[Random.nextInt(glyphs.length)] }.joinToString("")
                delay(70)
            }
            shown = word
            delay(1820); glitch = 2; delay(70); glitch = -2; delay(70); glitch = 0
            delay(4300)
        }
    }
    val red = Brush.verticalGradient(listOf(Color(0xFFFFD9DD), Color(0xFFFF7A86), Accent, Color(0xFF7D0F1C)))
    Box {
        if (glitch != 0) Text(word, modifier = Modifier.offset(x = glitch.dp).alpha(0.32f),
            style = TextStyle(fontFamily = Pixel, fontSize = 20.sp, letterSpacing = 4.sp, color = Accent))
        Text(shown, style = TextStyle(fontFamily = Pixel, fontSize = 20.sp, letterSpacing = 4.sp, brush = red))
        Row(Modifier.align(Alignment.TopEnd).offset(x = 34.dp, y = (-10).dp), verticalAlignment = Alignment.Bottom) {
            Text("by", color = Text2, fontSize = 8.sp)
            Spacer(Modifier.width(2.dp))
            Text("g4ls", color = Color(0xFFFFC2C8), fontSize = 14.sp, fontFamily = Signature)
        }
    }
}
