package dev.selfhostedradio.app

import android.graphics.Color
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.selfhostedradio.app.ui.home.HomeScreen
import dev.selfhostedradio.app.ui.home.HomeViewModel
import dev.selfhostedradio.app.ui.settings.SettingsScreen
import dev.selfhostedradio.app.ui.settings.SettingsViewModel
import dev.selfhostedradio.app.ui.theme.RadioTheme
import dev.selfhostedradio.app.ui.theme.isDarkTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val container get() = (application as RadioApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // Wait for the saved theme before the first frame so the wrong colors never flash.
            val settings = container.settings.settings.collectAsStateWithLifecycle(initialValue = null).value
                ?: return@setContent
            val dark = isDarkTheme(settings.themeMode)
            // Status/nav bar icons follow the app's brightness, not just the system's.
            DisposableEffect(dark) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }
            RadioTheme(mode = settings.themeMode, seed = settings.themeSeed) {
                var showSettings by rememberSaveable { mutableStateOf(false) }
                BackHandler(enabled = showSettings) { showSettings = false }
                val spec = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()

                AnimatedContent(
                    targetState = showSettings,
                    transitionSpec = {
                        if (targetState) {
                            slideInHorizontally(spec) { it } togetherWith slideOutHorizontally(spec) { -it / 3 }
                        } else {
                            slideInHorizontally(spec) { -it / 3 } togetherWith slideOutHorizontally(spec) { it }
                        }
                    },
                    label = "screen",
                ) { settings ->
                    if (settings) {
                        SettingsScreen(
                            viewModel = viewModel { SettingsViewModel(container) },
                            onBack = { showSettings = false },
                        )
                    } else {
                        HomeScreen(
                            viewModel = viewModel { HomeViewModel(container) },
                            onOpenSettings = { showSettings = true },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            runCatching { container.player.connect() }
                .onFailure { Log.e("MainActivity", "couldn't connect to playback service", it) }
        }
    }

    override fun onStop() {
        container.player.disconnect()
        super.onStop()
    }
}
