package app.parley

import android.app.LocaleManager
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.parley.navigation.LocalAppGraph
import app.parley.languages.suggestedLanguages
import app.parley.navigation.ParleyNav
import app.parley.navigation.graphViewModel
import app.parley.onboarding.OnboardingRoute
import app.parley.onboarding.OnboardingViewModel
import app.parley.ui.common.QuietLinks
import app.parley.ui.theme.ParleyTheme
import app.parley.ui.theme.isDark

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val graph = appGraph
        setContent {
            // Nothing is drawn until the settings are read, so the wrong theme or onboarding never flashes by.
            val settings by graph.settings.settings.collectAsStateWithLifecycle(null)
            settings?.let {
                val dark = isDark(it.theme)
                LaunchedEffect(dark) {
                    val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                    enableEdgeToEdge(bars, bars)
                }
                ParleyTheme(it.theme, it.dynamicColor) {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        CompositionLocalProvider(LocalAppGraph provides graph) {
                            QuietLinks {
                                if (it.onboardingDone) ParleyNav()
                                else OnboardingRoute(graphViewModel { app, saved -> OnboardingViewModel(app, saved, suggestedLanguages(getSystemService(LocaleManager::class.java).systemLocales)) })
                            }
                        }
                    }
                }
            }
        }
    }
}
