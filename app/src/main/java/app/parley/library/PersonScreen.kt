package app.parley.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.parley.core.Party
import app.parley.ui.common.Avatar
import app.parley.ui.common.BackButton
import app.parley.ui.common.ContentWidth
import app.parley.ui.common.Loading
import app.parley.ui.common.partyName
import app.parley.ui.common.sharedAvatar
import app.parley.ui.theme.page

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonScreen(state: PersonUiState, onBack: () -> Unit, openCall: (String) -> Unit, bottomBar: @Composable () -> Unit = {}) {
    val list = rememberLazyListState()
    // The name is large on the page, and moves into the bar once it has scrolled away.
    val nameInBar by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    val page = MaterialTheme.colorScheme.page
    Scaffold(
        containerColor = page,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = bottomBar,
        topBar = {
            TopAppBar(
                { AnimatedVisibility(nameInBar, enter = fadeIn(), exit = fadeOut()) { state.party?.let { Text(it.title(), maxLines = 1, overflow = TextOverflow.Ellipsis) } } },
                navigationIcon = { BackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = page, scrolledContainerColor = page),
            )
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(top = insets.calculateTopPadding()), contentAlignment = Alignment.TopCenter) {
            if (state.loading) Loading()
            else Box(Modifier.widthIn(max = ContentWidth)) {
                CallDays(
                    state.days, "", state.backupOn, { openCall(it.recording.id) },
                    PaddingValues(bottom = insets.calculateBottomPadding() + 16.dp), list,
                ) { state.party?.let { Person(it) } }
            }
        }
    }
}

@Composable
private fun Person(party: Party) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 12.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
) {
    Avatar(party.name, party.key, Modifier.sharedAvatar(personAvatarKey(party.key)), 128.dp)
    Text(party.title(), Modifier.padding(top = 12.dp).semantics { heading() }, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.headlineMediumEmphasized)
    Text(callsAndNumber(party), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Party.title() = partyName(LocalContext.current, name, number)
