package app.parley.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.activity.InlineAction
import app.parley.core.GeminiModel
import app.parley.ui.common.isolate

/** Google's own page on what each model costs, which have a free quota and what is done with the data. */
private const val PRICES_PAGE = "https://aistudio.google.com/docs/pricing"

/** Which model gets the calls. Says so when Google no longer gives the user the chosen one, because Gemini then rests. */
@Composable
fun GeminiModelRow(state: SettingsUiState, onClick: () -> Unit) {
    val chosen = state.settings.geminiModel
    val refused = chosen in state.geminiModels.refused
    SettingRow(
        stringResource(R.string.gemini_model),
        when {
            chosen == null -> stringResource(R.string.gemini_model_auto)
            refused -> stringResource(R.string.gemini_model_refused, isolate(state.nameOf(chosen)))
            else -> isolate(state.nameOf(chosen))
        },
        onClick, if (refused) Icons.Outlined.ErrorOutline else Icons.Outlined.Tune,
        titleColor = if (refused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
fun GeminiModelDialog(state: SettingsUiState, onSelect: (id: String?) -> Unit, onDismiss: () -> Unit) {
    val links = LocalUriHandler.current
    val chosen = state.settings.geminiModel
    val (listed, refused) = state.geminiModels
    // The choice stays in sight when Google has stopped listing it, or when there is no list yet.
    val shown = if (chosen == null || listed.any { it.id == chosen }) listed else listOf(GeminiModel(chosen, chosen)) + listed
    ChoiceDialog(
        stringResource(R.string.gemini_model),
        listOf(Choice<String?>(null, stringResource(R.string.gemini_model_auto), stringResource(R.string.gemini_model_auto_detail))) +
            shown.map {
                Choice<String?>(
                    it.id, isolate(it.name),
                    if (it.id in refused) stringResource(R.string.gemini_model_not_offered) else isolate(it.id).takeIf { _ -> it.name != it.id },
                )
            },
        chosen, onSelect, onDismiss,
    ) {
        Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp)) {
            when (state.modelList) {
                ModelList.LOADED -> Unit
                ModelList.LOADING -> Text(stringResource(R.string.gemini_model_loading))
                ModelList.UNREACHABLE -> Text(stringResource(R.string.gemini_model_unreachable), color = MaterialTheme.colorScheme.error)
            }
            Text(stringResource(R.string.gemini_model_text))
            InlineAction(stringResource(R.string.gemini_model_prices), { links.openUri(PRICES_PAGE) })
        }
    }
}

private fun SettingsUiState.nameOf(id: String) = geminiModels.listed.find { it.id == id }?.name ?: id
