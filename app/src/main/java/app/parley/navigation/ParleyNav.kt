package app.parley.navigation

import android.Manifest.permission.READ_MEDIA_AUDIO
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.parley.AppGraph
import app.parley.activity.ActivitySheet
import app.parley.activity.ActivityViewModel
import app.parley.backup.ConsentLauncher
import app.parley.backup.attemptSentence
import app.parley.call.CallRoute
import app.parley.call.CallViewModel
import app.parley.call.copyText
import app.parley.folder.rememberFolderActions
import app.parley.freeup.FreeUpRoute
import app.parley.freeup.FreeUpViewModel
import app.parley.library.LibraryActions
import app.parley.library.LibraryScreen
import app.parley.library.LibraryViewModel
import app.parley.library.PersonScreen
import app.parley.library.PersonViewModel
import app.parley.languages.LanguagesCard
import app.parley.onboarding.isGranted
import app.parley.onboarding.openAppSettings
import app.parley.onboarding.rememberBackgroundRestricted
import app.parley.onboarding.rememberGranted
import app.parley.onboarding.rememberPermissionRequest
import app.parley.player.NowPlayingBar
import app.parley.settings.AboutScreen
import app.parley.settings.GeminiCallsRoute
import app.parley.settings.GeminiCallsViewModel
import app.parley.settings.SettingsRoute
import app.parley.settings.SettingsViewModel
import app.parley.settings.WordsRoute
import app.parley.settings.WordsViewModel
import app.parley.settings.bugDetails
import app.parley.ui.common.LocalScreenScope
import app.parley.ui.common.LocalSharedScope
import app.parley.updates.UpdateActions
import app.parley.updates.UpdateBanner
import app.parley.updates.UpdateSteps
import app.parley.updates.UpdateViewModel
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object LibraryDestination
@Serializable data class PersonDestination(val key: String)
@Serializable data class CallDestination(val id: String, val query: String? = null)
@Serializable data object SettingsDestination
@Serializable data object FreeUpDestination
@Serializable data object AboutDestination
@Serializable data object WordsDestination
@Serializable data object GeminiCallsDestination

val LocalAppGraph = staticCompositionLocalOf<AppGraph> { error("No AppGraph") }

@Composable
inline fun <reified T : ViewModel> graphViewModel(crossinline create: (AppGraph, SavedStateHandle) -> T): T {
    val graph = LocalAppGraph.current
    return viewModel(factory = viewModelFactory { initializer { create(graph, createSavedStateHandle()) } })
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun ParleyNav(nav: NavHostController = rememberNavController()) {
    // A new screen comes a short way from the side reading goes to, which in Hebrew is the left, and returns there.
    val move = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    // Of the whole app and not of one screen: coming back to the library is not opening Parley.
    val updates = graphViewModel { app, _ -> UpdateViewModel(app) }
    LifecycleStartEffect(updates) {
        updates.opened()
        onStopOrDispose { updates.left() }
    }
    SharedTransitionLayout {
        CompositionLocalProvider(LocalSharedScope provides this) {
            NavHost(
                nav, LibraryDestination,
                enterTransition = { slideIntoContainer(SlideDirection.Start, move) { it / 6 } + fadeIn(fade) },
                exitTransition = { fadeOut(fade) },
                popEnterTransition = { fadeIn(fade) },
                popExitTransition = { slideOutOfContainer(SlideDirection.End, move) { it / 6 } + fadeOut(fade) },
            ) { destinations(nav, updates) }
        }
    }
}

private fun NavGraphBuilder.destinations(nav: NavHostController, updates: UpdateViewModel) {
    screen<LibraryDestination> { Library(nav, updates) }
    screen<PersonDestination> { entry ->
        val key = entry.toRoute<PersonDestination>().key
        val state by graphViewModel { graph, _ -> PersonViewModel(graph, key) }.state.collectAsStateWithLifecycle()
        PersonScreen(state, nav::back, { nav.openCall(it) }) { NowPlaying(nav) }
    }
    screen<CallDestination> { entry ->
        val (id, query) = entry.toRoute<CallDestination>()
        CallRoute(graphViewModel { graph, saved -> CallViewModel(graph, id, saved, query) }, nav::back)
    }
    screen<SettingsDestination> {
        SettingsRoute(
            graphViewModel { graph, _ -> SettingsViewModel(graph) }, graphViewModel { graph, _ -> UpdateViewModel(graph) }, nav::back,
            onFreeUp = dropUnlessResumed { nav.navigate(FreeUpDestination) },
            onAbout = dropUnlessResumed { nav.navigate(AboutDestination) },
            onWords = dropUnlessResumed { nav.navigate(WordsDestination) },
            onGeminiCalls = { nav.navigate(GeminiCallsDestination) { launchSingleTop = true } },
        )
    }
    screen<FreeUpDestination> { FreeUpRoute(graphViewModel { graph, saved -> FreeUpViewModel(graph, saved) }, nav::back) }
    screen<WordsDestination> { WordsRoute(graphViewModel { graph, _ -> WordsViewModel(graph) }, nav::back) }
    screen<GeminiCallsDestination> { GeminiCallsRoute(graphViewModel { graph, _ -> GeminiCallsViewModel(graph) }, nav::back) }
    screen<AboutDestination> {
        val graph = LocalAppGraph.current
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        AboutScreen({ scope.launch { context.copyText(bugDetails(context, graph)) } }, nav::back)
    }
}

/** A destination whose avatars can move to the next screen and back. */
private inline fun <reified T : Any> NavGraphBuilder.screen(crossinline content: @Composable (NavBackStackEntry) -> Unit) =
    composable<T> { entry -> CompositionLocalProvider(LocalScreenScope provides this) { content(entry) } }

@Composable
private fun Library(nav: NavHostController, updates: UpdateViewModel) {
    val graph = LocalAppGraph.current
    val viewModel = graphViewModel { app, saved -> LibraryViewModel(app, saved) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity by graph.activity.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showActivity by rememberSaveable { mutableStateOf(false) }
    val connect by viewModel.connector.state.collectAsStateWithLifecycle()
    ConsentLauncher(viewModel.connector)
    val snackbar = remember { SnackbarHostState() }
    val connectProblem = connect.problem?.let { stringResource(it.attemptSentence) }
    LaunchedEffect(connect) { connectProblem?.let { snackbar.showSnackbar(it) } }
    val update by updates.state.collectAsStateWithLifecycle()
    var showNotes by rememberSaveable { mutableStateOf(false) }
    UpdateSteps(updates, update, snackbar, showNotes) { showNotes = false }
    var askLanguages by rememberSaveable { mutableStateOf(!graph.hints.languagesSeen) }
    fun languagesSeen() {
        graph.hints.languagesSeen = true
        askLanguages = false
    }
    val news: (@Composable () -> Unit)? = if (!askLanguages || activity.callLanguages.isEmpty()) null else {
        {
            LanguagesCard(activity.callLanguages, dropUnlessResumed { languagesSeen(); nav.navigate(SettingsDestination) }, ::languagesSeen)
        }
    }
    val banner: (@Composable () -> Unit)? = update.forBanner?.let {
        { UpdateBanner(update, it, UpdateActions(updates::install, { showNotes = true }, updates::closeBanner, updates::mute)) }
    }
    val askFor = rememberPermissionRequest { if (context.isGranted(READ_MEDIA_AUDIO)) viewModel.refresh() }
    LibraryScreen(
        state, activity, canReadAudio = READ_MEDIA_AUDIO in rememberGranted(),
        LibraryActions(
            search = viewModel::search, filterBy = viewModel::filterBy, show = viewModel::show, refresh = viewModel::refresh,
            // A call found by what was said opens at the place where it was said.
            openCall = { nav.openCall(it.recording.id, state.query.takeIf { _ -> it.snippet != null }) },
            openPerson = { nav.navigate(PersonDestination(it)) { launchSingleTop = true } },
            openActivity = { showActivity = true }, signIn = viewModel.connector::connect,
            openFreeUp = dropUnlessResumed { nav.navigate(FreeUpDestination) },
            openSettings = dropUnlessResumed { nav.navigate(SettingsDestination) },
            allowAudio = { askFor(listOf(READ_MEDIA_AUDIO)) }, openAppSettings = context::openAppSettings,
            folder = rememberFolderActions(snackbar, viewModel::readFrom),
        ),
        snackbar, news, banner, rememberBackgroundRestricted(),
    ) { NowPlaying(nav) }
    if (showActivity) ActivitySheet(graphViewModel { app, _ -> ActivityViewModel(app) }) { showActivity = false }
}

@Composable
private fun NowPlaying(nav: NavHostController) {
    val player = LocalAppGraph.current.player
    val state by player.state.collectAsStateWithLifecycle()
    NowPlayingBar(state, { state.recordingId?.let { nav.openCall(it) } }, player::pause, player::resume, player::close)
}

/** A double tap on Back must not pop the library as well and leave an empty screen. */
private fun NavHostController.back() { if (previousBackStackEntry != null) popBackStack() }
private fun NavHostController.openCall(id: String, query: String? = null) = navigate(CallDestination(id, query)) { launchSingleTop = true }
