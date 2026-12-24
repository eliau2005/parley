package app.parley.preview

import android.content.res.Configuration.UI_MODE_NIGHT_YES
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.SavedStateHandle
import app.parley.AppGraph
import app.parley.call.CallRoute
import app.parley.call.CallViewModel
import app.parley.fake.FakeAppGraph
import app.parley.fake.SampleData
import app.parley.freeup.FreeUpRoute
import app.parley.freeup.FreeUpViewModel
import app.parley.navigation.LocalAppGraph
import app.parley.navigation.ParleyNav
import app.parley.settings.SettingsRoute
import app.parley.settings.SettingsViewModel
import app.parley.updates.UpdateViewModel
import app.parley.ui.theme.ParleyTheme

@Preview(name = "English", showBackground = true)
@Preview(name = "Hebrew, dark", locale = "iw", uiMode = UI_MODE_NIGHT_YES, showBackground = true)
@Preview(name = "Large text", fontScale = 2f, showBackground = true)
annotation class ScreenPreviews

@Composable
private fun WithFakes(content: @Composable (AppGraph) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val graph = remember { FakeAppGraph(context, scope) }
    ParleyTheme { CompositionLocalProvider(LocalAppGraph provides graph) { content(graph) } }
}

@ScreenPreviews @Composable
private fun LibraryPreview() = WithFakes { ParleyNav() }

@ScreenPreviews @Composable
private fun CallPreview() = WithFakes { graph ->
    CallRoute(remember { CallViewModel(graph, SampleData.calls.first().id, SavedStateHandle()) }) {}
}

@ScreenPreviews @Composable
private fun SettingsPreview() = WithFakes { graph -> SettingsRoute(remember { SettingsViewModel(graph) }, remember { UpdateViewModel(graph) }, {}, {}, {}, {}) }

@ScreenPreviews @Composable
private fun FreeUpPreview() = WithFakes { graph -> FreeUpRoute(remember { FreeUpViewModel(graph, SavedStateHandle()) }) {} }
