package app.parley.ui.common

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import app.parley.R

const val SOURCE_PAGE = "https://github.com/eliau2005/parley"
/** Where every new version is announced. */
const val NEWS_CHANNEL = "https://t.me/ParleyAndroid"

/** Opens links, and does nothing on a phone without a browser, where the platform's own handler would throw. */
class QuietUriHandler(private val platform: UriHandler) : UriHandler {
    override fun openUri(uri: String) {
        try {
            platform.openUri(uri)
        } catch (_: IllegalArgumentException) {
            // Nothing on this phone can show a web page.
        }
    }
}

@Composable
fun QuietLinks(content: @Composable () -> Unit) {
    val platform = LocalUriHandler.current
    CompositionLocalProvider(LocalUriHandler provides remember(platform) { QuietUriHandler(platform) }, content = content)
}

/** Shown wherever Drive can be connected, so that it can be read before deciding. */
@Composable
fun PrivacyLink(modifier: Modifier = Modifier) {
    val links = LocalUriHandler.current
    val page = stringResource(R.string.privacy_url)
    QuietButton({ links.openUri(page) }, modifier) { Text(stringResource(R.string.privacy_policy)) }
}
