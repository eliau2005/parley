package app.parley.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.parley.BuildConfig
import app.parley.R
import app.parley.core.CallLanguages
import app.parley.languages.languageNames
import app.parley.languages.screenLocale
import app.parley.ui.common.ContentWidth
import app.parley.ui.common.PageScaffold
import app.parley.ui.common.isolate
import app.parley.ui.common.ltr

private const val SOURCE = "https://github.com/eliau2005/parley"
private const val NOTICES = "$SOURCE/blob/main/THIRD_PARTY_NOTICES.md"
private const val APACHE_2 = "https://www.apache.org/licenses/LICENSE-2.0"
private const val CC_BY_4 = "https://creativecommons.org/licenses/by/4.0/"

private data class Credit(val name: String, val what: Int, val source: String)

private val Credits = listOf(
    Credit("3D-Speaker CAM++", R.string.credit_campplus, "https://github.com/modelscope/3D-Speaker"),
    Credit("sherpa-onnx", R.string.credit_sherpa, "https://github.com/k2-fsa/sherpa-onnx"),
    Credit("AndroidX, Jetpack Compose, Kotlin, OkHttp", R.string.credit_libraries, "https://developer.android.com/jetpack"),
)

@Composable
fun AboutScreen(onCopyDetails: () -> Unit = {}, onBack: () -> Unit) {
    val links = LocalUriHandler.current
    val privacy = stringResource(R.string.privacy_url)
    PageScaffold(stringResource(R.string.about_title), onBack) { insets ->
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = ContentWidth).padding(bottom = 24.dp)) {
                Column(Modifier.padding(horizontal = 28.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.about_text), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.version, ltr(BuildConfig.VERSION_NAME)), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SettingsGroup(null) {
                    row { SettingRow(stringResource(R.string.privacy_policy), onClick = { links.openUri(privacy) }) }
                    row { SettingRow(stringResource(R.string.open_source), ltr("github.com/eliau2005/parley"), { links.openUri(SOURCE) }) }
                    row { SettingRow(stringResource(R.string.copy_details), stringResource(R.string.copy_details_detail), onCopyDetails) }
                }
                SettingsGroup(R.string.credits) {
                    // Every model says itself whose it is.
                    CallLanguages.ALL.groupBy { it.model }.forEach { (model, languages) ->
                        row {
                            val spoken = languageNames(languages.map { it.code }.toSet(), screenLocale())
                            SettingRow(ltr(model.name), stringResource(R.string.credit_model, spoken, isolate(model.author), ltr(model.licence.title)),
                                { links.openUri(model.source) })
                        }
                    }
                    Credits.forEach { row { SettingRow(ltr(it.name), stringResource(it.what), { links.openUri(it.source) }) } }
                }
                SettingsGroup(R.string.licences) {
                    row { SettingRow(stringResource(R.string.notices), onClick = { links.openUri(NOTICES) }) }
                    row { SettingRow("Creative Commons BY 4.0", onClick = { links.openUri(CC_BY_4) }) }
                    row { SettingRow("Apache License 2.0", onClick = { links.openUri(APACHE_2) }) }
                }
            }
        }
    }
}
