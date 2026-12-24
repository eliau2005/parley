package app.parley.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.activity.InlineAction
import app.parley.core.GeminiKeyCheck
import app.parley.ui.common.QuietButton

private const val KEY_PAGE = "https://aistudio.google.com/apikey"

/** Says what leaves the phone before anything can, and takes the key when none is stored. */
@Composable
fun GeminiKeyDialog(dialog: GeminiDialog.Open, keySet: Boolean, onAccept: (key: String?) -> Unit, onDismiss: () -> Unit) {
    // Not rememberSaveable: a key must not be written into the saved state of the activity.
    var key by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.gemini_dialog_title)) },
        text = {
            GeminiKeyForm(dialog, keySet, key) { key = it }
        },
        confirmButton = {
            QuietButton({ onAccept(key.takeUnless { keySet }) }, enabled = !dialog.checking && (keySet || key.isNotBlank())) {
                Text(stringResource(if (dialog.checking) R.string.gemini_checking else R.string.gemini_accept))
            }
        },
        dismissButton = { QuietButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun GeminiKeyForm(dialog: GeminiDialog.Open, keySet: Boolean, key: String, onKey: (String) -> Unit) {
    val links = LocalUriHandler.current
    Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.gemini_privacy))
        if (keySet) return@Column
        Text(stringResource(R.string.gemini_key_how))
        InlineAction(stringResource(R.string.gemini_get_key), { links.openUri(KEY_PAGE) })
        OutlinedTextField(
            key, onKey, Modifier.fillMaxWidth(), enabled = !dialog.checking, singleLine = true,
            label = { Text(stringResource(R.string.gemini_key)) },
            isError = dialog.problem != null,
            supportingText = dialog.problem?.let { { Text(stringResource(it.sentence)) } },
            visualTransformation = PasswordVisualTransformation(),
            textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        )
    }
}

private val GeminiKeyCheck.sentence: Int
    get() = when (this) {
        GeminiKeyCheck.NO_NETWORK -> R.string.gemini_no_network
        else -> R.string.gemini_invalid
    }
