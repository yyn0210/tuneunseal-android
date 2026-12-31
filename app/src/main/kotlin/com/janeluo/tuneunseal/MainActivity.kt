package com.janeluo.tuneunseal

import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.janeluo.tuneunseal.designsystem.component.LocalReduceMotion
import com.janeluo.tuneunseal.designsystem.theme.TuneUnsealTheme
import com.janeluo.tuneunseal.ui.TuneUnsealApp

/**
 * Single-Activity Compose host. Wires the M2 shell and publishes the system
 * "remove animations" switch (`Settings.Global.ANIMATOR_DURATION_SCALE == 0`)
 * through [LocalReduceMotion] so explicit animations become immediate.
 */
class MainActivity : ComponentActivity() {
    private var reduceMotion by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reduceMotion = isReduceMotionEnabled()
        enableEdgeToEdge()
        setContent {
            CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
                TuneUnsealTheme {
                    TuneUnsealApp()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        reduceMotion = isReduceMotionEnabled()
    }

    private fun isReduceMotionEnabled(): Boolean = runCatching {
        Settings.Global.getFloat(
            contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }.getOrDefault(false)
}
