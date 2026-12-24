package app.parley.ui.common

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import app.parley.ui.theme.page

/** A page of groups under a large title that shrinks into the bar as the page scrolls. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageScaffold(
    title: String, onBack: () -> Unit, snackbar: SnackbarHostState = remember { SnackbarHostState() },
    bottomBar: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit,
) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val color = MaterialTheme.colorScheme.page
    Scaffold(
        Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = color, contentWindowInsets = WindowInsets.safeDrawing, bottomBar = bottomBar,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            MediumFlexibleTopAppBar(
                { Text(title, Modifier.semantics { heading() }, fontWeight = FontWeight.Bold) }, navigationIcon = { BackButton(onBack) }, scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = color, scrolledContainerColor = color),
            )
        },
        content = content,
    )
}
