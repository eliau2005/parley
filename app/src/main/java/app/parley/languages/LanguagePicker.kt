package app.parley.languages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.core.CallLanguage
import app.parley.core.CallLanguages
import app.parley.ui.common.HeroIcon
import app.parley.ui.common.HeroShapes
import app.parley.ui.common.LocalGroupPlace
import app.parley.ui.common.QuietButton
import app.parley.ui.common.RowGroup
import app.parley.ui.common.TonalButton
import app.parley.ui.common.groupColors
import app.parley.ui.common.groupSwitchShapes
import app.parley.ui.common.isolate
import app.parley.ui.common.rememberFormats
import app.parley.ui.theme.group

/** Every language Parley can transcribe, all alike. The list may be long, so the screen around it has to scroll. */
@Composable
fun LanguagePicker(selected: Set<String>, onSelect: (Set<String>) -> Unit, languages: List<CallLanguage> = CallLanguages.ALL) {
    val locale = screenLocale()
    var search by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
        if (languages.size > SEARCH_FROM) OutlinedTextField(
            search, { search = it }, Modifier.fillMaxWidth(), singleLine = true, shape = MaterialTheme.shapes.extraLarge,
            leadingIcon = { Icon(Icons.Outlined.Search, null) }, placeholder = { Text(stringResource(R.string.search_languages)) },
        )
        val shown = sortedByName(languages, locale).filter { language ->
            listOf(languageName(language.code, locale), ownName(language.code)).any { it.contains(search.trim(), ignoreCase = true) }
        }
        if (shown.isEmpty()) Text(stringResource(R.string.no_such_language), color = MaterialTheme.colorScheme.onSurfaceVariant)
        RowGroup {
            shown.forEach { language ->
                row {
                    val on = language.code in selected
                    LanguageRow(language.code, on) { onSelect(if (on) selected - language.code else selected + language.code) }
                }
            }
        }
    }
}

@Composable
private fun LanguageRow(code: String, on: Boolean, onClick: () -> Unit) {
    val (index, count) = LocalGroupPlace.current
    val name = languageName(code, screenLocale())
    val own = ownName(code)
    val colors = groupColors()
    SegmentedListItem(
        on, { _: Boolean -> onClick() }, groupSwitchShapes(index, count), Modifier.semantics { role = Role.Checkbox },
        leadingContent = { Checkbox(on, onCheckedChange = null) }, verticalAlignment = Alignment.CenterVertically,
        supportingContent = if (own == name) null else ({ Text(isolate(own), color = MaterialTheme.colorScheme.onSurfaceVariant) }),
        colors = colors.copy(selectedContainerColor = colors.containerColor, selectedContentColor = colors.contentColor,
            selectedLeadingContentColor = colors.leadingContentColor),
    ) { Text(name, style = MaterialTheme.typography.titleMediumEmphasized) }
}

/** What more than one language means, for those who chose it. */
@Composable
fun SeveralLanguagesNote(selected: Set<String>) {
    if (CallLanguages.models(selected).size > 1) Text(stringResource(R.string.several_languages),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Says beforehand what a change will download and delete. [ready]: the models of the languages chosen so far are here. */
@Composable
fun LanguagesDialog(chosen: Set<String>, ready: Boolean, onSave: (Set<String>) -> Unit, onDismiss: () -> Unit) {
    var picked by rememberSaveable { mutableStateOf(chosen.toList()) }
    val selected = picked.toSet()
    val locale = screenLocale()
    val formats = rememberFormats()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.call_languages)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.call_languages_text))
                LanguagePicker(selected, { picked = it.toList() })
                SeveralLanguagesNote(selected)
                val had = CallLanguages.files(chosen).map { it.path }
                val needs = CallLanguages.files(selected)
                val more = needs.filter { it.path !in had }.sumOf { it.bytes }
                // A language that stays may move to another model, which is not worth a word.
                val gone = CallLanguages.of(chosen - selected).filter { language ->
                    language.model.files.encoder.path.let { path -> path in had && needs.none { it.path == path } }
                }
                if (selected.isNotEmpty() && more > 0) Text(stringResource(
                    R.string.languages_download, formats.size(if (ready) more else CallLanguages.bytes(selected))))
                if (selected.isNotEmpty() && gone.isNotEmpty()) Text(stringResource(
                    R.string.languages_delete, languageNames(gone.map { it.code }.toSet(), locale)))
            }
        },
        confirmButton = {
            QuietButton({ onDismiss(); onSave(selected) }, enabled = selected.isNotEmpty() && selected != chosen) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { QuietButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** For people who set Parley up before it asked about languages. Shown until it is closed or followed. */
@Composable
fun LanguagesCard(chosen: Set<String>, onChoose: () -> Unit, onDismiss: () -> Unit) = Surface(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.group,
) {
    Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            HeroIcon(Icons.Outlined.Translate, HeroShapes.softCookie, size = 40.dp)
            Text(stringResource(R.string.languages_card_title), Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.titleMediumEmphasized)
            IconButton(onDismiss) { Icon(Icons.Outlined.Close, stringResource(R.string.close)) }
        }
        Text(stringResource(R.string.languages_card_text, languageNames(chosen, screenLocale())), Modifier.padding(end = 12.dp, bottom = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TonalButton(onChoose) { Text(stringResource(R.string.choose_languages)) }
    }
}

private const val SEARCH_FROM = 8
