package com.janeluo.tuneunseal

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.janeluo.tuneunseal.designsystem.theme.TuneUnsealTheme
import com.janeluo.tuneunseal.ui.TuneUnsealApp

/**
 * Single-Activity Compose host. M1 wires the local-library navigation shell;
 * no business logic lives here.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TuneUnsealTheme {
                TuneUnsealApp()
            }
        }
    }
}
