package app.malgyeol

import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.malgyeol.core.document.DocumentHost
import app.malgyeol.feature.export.ExportRoute
import app.malgyeol.feature.home.EditFailureHost
import app.malgyeol.feature.home.HomeRoute
import app.malgyeol.feature.home.ImportNoticeHost
import app.malgyeol.feature.home.trash.TrashRoute
import app.malgyeol.feature.recording.RecordingOutcomeHost
import app.malgyeol.feature.recording.RecordingRequests
import app.malgyeol.feature.recording.RecordingRoute
import app.malgyeol.feature.recording.RecoveryNoticeHost
import app.malgyeol.feature.settings.SettingsPlace
import app.malgyeol.feature.settings.SettingsRoute
import app.malgyeol.feature.settings.advanced.BenchmarkRoute
import app.malgyeol.feature.settings.advanced.DiagnosticsRoute
import app.malgyeol.feature.settings.licenses.LicensesRoute
import app.malgyeol.feature.settings.models.ModelDownloadHost
import app.malgyeol.feature.settings.models.ModelDownloadViewModel
import app.malgyeol.feature.settings.models.ModelGuideHost
import app.malgyeol.feature.settings.models.ModelProgressPanel
import app.malgyeol.feature.settings.models.ModelsRoute
import app.malgyeol.feature.settings.storage.StorageRoute
import app.malgyeol.feature.transcript.FoundPlace
import app.malgyeol.feature.transcript.TranscriptRoute
import app.malgyeol.feature.transcript.dictionary.DictionaryRoute
import kotlinx.serialization.Serializable

@Serializable private data object Home
@Serializable private data object Record

/** 홈에서 찾은 줄로 바로 갈 때만 [lineId] 와 [query] 가 있다. */
@Serializable private data class Transcript(val recordingId: String, val lineId: Long? = null, val query: String? = null)

@Serializable private data class Export(val recordingId: String)
@Serializable private data object Trash
@Serializable private data object Settings
@Serializable private data object Models
@Serializable private data object Words
@Serializable private data object Storage
@Serializable private data object Licenses
@Serializable private data object Diagnostics
@Serializable private data object Speed

private const val TRANSITION_MILLIS = 260

/** @param work 켜자마자 하던 일. 그 위로는 먼저 말을 걸지 않는다. */
@Composable
fun MalgyeolNavigation(
    requests: RecordingRequests,
    work: OngoingWork,
    navigation: NavHostController = rememberNavController(),
    download: ModelDownloadViewModel = hiltViewModel(),
) {
    LaunchedEffect(download) { download.onLaunch(work::isAny) }
    val close: () -> Unit = { navigation.popBackStack(Home, inclusive = false) }
    // 물러나는 화면의 단추는 사라질 때까지 눌린다. 두 번째 누름이 밑에 있던 화면까지 치우면 홈마저 없어진다.
    fun back(from: NavBackStackEntry): () -> Unit = { if (navigation.currentBackStackEntry == from) navigation.popBackStack() }
    val openModels: () -> Unit = { navigation.navigate(Models) { launchSingleTop = true } }
    val openWords: () -> Unit = { navigation.navigate(Words) { launchSingleTop = true } }
    val openTrash: () -> Unit = { navigation.navigate(Trash) { launchSingleTop = true } }
    val openExport: (String) -> Unit = { navigation.navigate(Export(it)) { launchSingleTop = true } }
    NavHost(
        navController = navigation,
        startDestination = Home,
        modifier = Modifier.background(MaterialTheme.colorScheme.background),
        enterTransition = { slideIntoContainer(SlideDirection.Start, tween(TRANSITION_MILLIS)) { it / 6 } + fadeIn(tween(TRANSITION_MILLIS)) },
        exitTransition = { fadeOut(tween(TRANSITION_MILLIS)) },
        popEnterTransition = { fadeIn(tween(TRANSITION_MILLIS)) },
        popExitTransition = { slideOutOfContainer(SlideDirection.End, tween(TRANSITION_MILLIS)) { it / 6 } + fadeOut(tween(TRANSITION_MILLIS)) },
    ) {
        composable<Home> {
            HomeRoute(
                onRecord = { folderId ->
                    requests.make(folderId)
                    navigation.navigate(Record) { launchSingleTop = true }
                },
                onOpen = { navigation.navigate(Transcript(it)) { launchSingleTop = true } },
                onOpenFound = { id, lineId, query -> navigation.navigate(Transcript(id, lineId, query)) { launchSingleTop = true } },
                onExport = openExport,
                onTrash = openTrash,
                onWords = openWords,
                onSettings = { navigation.navigate(Settings) { launchSingleTop = true } },
                notice = {
                    UpdateNotice(it)
                    ModelProgressPanel(download, it)
                },
            )
        }
        composable<Record> { RecordingRoute(onClose = close) }
        composable<Transcript> { entry ->
            val (id, lineId, query) = entry.toRoute<Transcript>()
            val found = if (lineId != null && query != null) FoundPlace(lineId, query) else null
            TranscriptRoute(
                id, found, onClose = close, onExport = { openExport(id) },
                onInstallModels = { if (!download.askMissing()) openModels() }, onManageModels = openModels,
            )
        }
        composable<Export> { ExportRoute(it.toRoute<Export>().recordingId, onClose = back(it)) }
        composable<Trash> { TrashRoute(onClose = back(it)) }
        composable<Settings> {
            SettingsRoute(
                onClose = close,
                onOpen = { place ->
                    val route: Any = when (place) {
                        SettingsPlace.MODELS -> Models
                        SettingsPlace.WORDS -> Words
                        SettingsPlace.STORAGE -> Storage
                        SettingsPlace.LICENSES -> Licenses
                        SettingsPlace.DIAGNOSTICS -> Diagnostics
                    }
                    navigation.navigate(route) { launchSingleTop = true }
                },
                updates = { UpdateInfo() },
            )
        }
        composable<Models> { ModelsRoute(onClose = back(it), onDownload = download::ask) }
        composable<Words> { DictionaryRoute(onClose = back(it)) }
        composable<Storage> { StorageRoute(onClose = back(it), onOpenModels = openModels, onOpenTrash = openTrash) }
        composable<Licenses> { LicensesRoute(onClose = back(it)) }
        composable<Diagnostics> { DiagnosticsRoute(onClose = back(it), onBenchmark = { navigation.navigate(Speed) { launchSingleTop = true } }) }
        composable<Speed> { BenchmarkRoute(onClose = back(it)) }
    }

    val place by navigation.currentBackStackEntryAsState()
    RecordingOutcomeHost(
        onSettled = { savedId ->
            // 녹음 화면에 있었으면 방금 녹음한 것으로 옮긴다. 다른 화면을 보고 있었으면 그대로 둔다.
            if (navigation.currentDestination?.hasRoute<Record>() != true) return@RecordingOutcomeHost
            if (savedId == null) close() else navigation.navigate(Transcript(savedId)) { popUpTo(Home) }
        },
        onOpenTrash = openTrash,
        isFreeingSpace = place?.destination?.hasRoute<Trash>() != false, // 화면이 새로 만들어진 첫 순간에는 아직 모른다.
    )
    ModelGuideHost(onOpenModels = openModels)
    ModelDownloadHost(download)
    UpdateCheck()
    RecoveryNoticeHost()
    DocumentHost()
    EditFailureHost()
    // 녹음하는 중에 파일이 들어오면 녹음 화면을 치우지 않는다. 진행 상황은 알림에도 있다.
    ImportNoticeHost(
        onArrived = {
            download.close()
            if (navigation.currentDestination?.hasRoute<Record>() != true) close()
        },
    )
}
