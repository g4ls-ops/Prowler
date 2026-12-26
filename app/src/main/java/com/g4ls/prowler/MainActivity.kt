package com.g4ls.prowler

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AColor
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.view.WindowCompat

/** What only the Activity can do for the screens. */
interface Host {
    fun openLink(url: String)
    /** Turns alerts from this phone on or off; asks for the permission first. */
    fun phoneAlerts(on: Boolean, done: (Boolean) -> Unit)
    /** Keeps screenshots and the app switcher from showing the key while it is typed. */
    fun secure(on: Boolean)
}

class MainActivity : ComponentActivity(), Host {
    private var asked: ((Boolean) -> Unit)? = null
    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) setAlerts(true)
        else if (!shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        asked?.invoke(ok)
        asked = null
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Link.init(this)
        val still = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = AColor.TRANSPARENT
        window.navigationBarColor = AColor.TRANSPARENT
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Bg, surface = Surface1, onPrimary = OnAccent)) {
                CompositionLocalProvider(LocalTextStyle provides Base, LocalCardAlpha provides (1f - Look.cardT / 100f), LocalAnimations provides !still) {
                    ProwlerApp(this)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        WatchService.follow(this)
    }

    override fun openLink(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: ActivityNotFoundException) {}
    }

    private fun setAlerts(on: Boolean) {
        Link.store.alerts = on
        WatchService.follow(this)
    }

    override fun phoneAlerts(on: Boolean, done: (Boolean) -> Unit) {
        if (on && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            asked = done
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            setAlerts(on)
            done(on)
        }
    }

    override fun secure(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}
