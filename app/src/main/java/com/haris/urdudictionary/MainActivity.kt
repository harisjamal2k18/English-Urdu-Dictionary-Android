package com.haris.urdudictionary

import android.app.Activity
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.haris.urdudictionary.ui.DictionaryViewModel
import com.haris.urdudictionary.ui.screens.BookmarksScreen
import com.haris.urdudictionary.ui.screens.HistoryScreen
import com.haris.urdudictionary.ui.screens.LookupScreen
import com.haris.urdudictionary.ui.screens.SettingsScreen
import com.haris.urdudictionary.ui.speech.SpeechController
import com.haris.urdudictionary.ui.theme.UrduDictionaryTheme
import kotlinx.coroutines.launch

private enum class AppTab(val labelRes: Int, val icon: ImageVector) {
    LOOKUP(R.string.nav_lookup, Icons.Default.Search),
    HISTORY(R.string.nav_history, Icons.Default.History),
    BOOKMARKS(R.string.nav_bookmarks, Icons.Default.Bookmark),
    SETTINGS(R.string.nav_settings, Icons.Default.Settings)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            UrduDictionaryApp()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UrduDictionaryApp(viewModel: DictionaryViewModel = viewModel()) {
    val selectedTheme by viewModel.selectedTheme.collectAsStateWithLifecycle()
    val isSeeding by viewModel.isSeeding.collectAsStateWithLifecycle()
    val seedingLoadedCount by viewModel.seedingLoadedCount.collectAsStateWithLifecycle()
    val totalWords by viewModel.totalWords.collectAsStateWithLifecycle()
    val query by viewModel.searchQuery.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val selectedWord by viewModel.selectedWord.collectAsStateWithLifecycle()
    val isBookmarked by viewModel.isSelectedWordBookmarked.collectAsStateWithLifecycle()
    val historyItems by viewModel.historyItems.collectAsStateWithLifecycle()
    val historyAlphabetical by viewModel.historyAlphabetical.collectAsStateWithLifecycle()
    val bookmarkItems by viewModel.bookmarkItems.collectAsStateWithLifecycle()
    val bookmarksAlphabetical by viewModel.bookmarksAlphabetical.collectAsStateWithLifecycle()
    val suggestionLimit by viewModel.suggestionLimit.collectAsStateWithLifecycle()
    val historyLimit by viewModel.historyLimit.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(AppTab.LOOKUP) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    fun showMessage(message: String) {
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    val speechController = remember(context) {
        SpeechController(context) { statusMessage -> showMessage(statusMessage) }
    }
    DisposableEffect(speechController) {
        onDispose { speechController.shutdown() }
    }

    val voicePrompt = stringResource(R.string.voice_search_prompt)
    val voiceUnavailableMsg = stringResource(R.string.voice_search_unavailable)

    val voiceSearchLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spokenText = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spokenText.isNotEmpty()) {
                currentTab = AppTab.LOOKUP
                viewModel.onQueryChange(spokenText)
                viewModel.submitCurrentQuery()
            }
        }
    }

    fun launchVoiceSearch() {
        if (!SpeechController.isVoiceSearchAvailable(context, voicePrompt)) {
            showMessage(voiceUnavailableMsg)
            return
        }
        runCatching {
            voiceSearchLauncher.launch(SpeechController.buildVoiceSearchIntent(voicePrompt))
        }.onFailure {
            showMessage(voiceUnavailableMsg)
        }
    }

    UrduDictionaryTheme(themeOption = selectedTheme) {
        Scaffold(
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Text(
                            text = when (currentTab) {
                                AppTab.LOOKUP -> stringResource(R.string.app_name)
                                AppTab.HISTORY -> stringResource(R.string.nav_history)
                                AppTab.BOOKMARKS -> stringResource(R.string.nav_bookmarks)
                                AppTab.SETTINGS -> stringResource(R.string.nav_settings)
                            }
                        )
                    }
                )
            },
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                Surface(
                    color = NavigationBarDefaults.containerColor,
                    tonalElevation = NavigationBarDefaults.Elevation
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        NavigationBar(
                            containerColor = Color.Transparent,
                            tonalElevation = 0.dp,
                            windowInsets = WindowInsets(0, 0, 0, 0)
                        ) {
                            AppTab.entries.forEach { tab ->
                                NavigationBarItem(
                                    selected = currentTab == tab,
                                    onClick = { currentTab = tab },
                                    icon = { Icon(tab.icon, contentDescription = stringResource(tab.labelRes)) },
                                    label = { Text(stringResource(tab.labelRes)) }
                                )
                            }
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        Text(
                            text = stringResource(R.string.created_by),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 6.dp)
                        )
                    }
                }
            }
        ) { innerPadding ->
            when (currentTab) {
                AppTab.LOOKUP -> LookupScreen(
                    query = query,
                    isSeeding = isSeeding,
                    seedingLoadedCount = seedingLoadedCount,
                    suggestions = suggestions,
                    selectedWord = selectedWord,
                    isBookmarked = isBookmarked,
                    onQueryChange = viewModel::onQueryChange,
                    onClearSearch = viewModel::clearSearch,
                    onSearchSubmit = viewModel::submitCurrentQuery,
                    onVoiceSearchClick = ::launchVoiceSearch,
                    onSelectWord = { word -> viewModel.selectWord(word) },
                    onToggleBookmark = viewModel::toggleBookmarkForSelected,
                    onSpeakEnglish = speechController::speakEnglish,
                    onSpeakUrdu = speechController::speakUrdu,
                    onCopyText = { text ->
                        clipboardManager.setText(AnnotatedString(text))
                        showMessage("Copied to clipboard")
                    },
                    modifier = Modifier.padding(innerPadding)
                )

                AppTab.HISTORY -> HistoryScreen(
                    items = historyItems,
                    sortAlphabetical = historyAlphabetical,
                    onToggleSort = viewModel::toggleHistorySort,
                    onOpenWord = { id ->
                        viewModel.openWordById(id)
                        currentTab = AppTab.LOOKUP
                    },
                    onDeleteItem = viewModel::removeHistoryItem,
                    onClearAll = viewModel::clearHistory,
                    modifier = Modifier.padding(innerPadding)
                )

                AppTab.BOOKMARKS -> BookmarksScreen(
                    items = bookmarkItems,
                    sortAlphabetical = bookmarksAlphabetical,
                    onToggleSort = viewModel::toggleBookmarksSort,
                    onOpenWord = { id ->
                        viewModel.openWordById(id)
                        currentTab = AppTab.LOOKUP
                    },
                    onRemoveBookmark = viewModel::removeBookmark,
                    modifier = Modifier.padding(innerPadding)
                )

                AppTab.SETTINGS -> SettingsScreen(
                    selectedTheme = selectedTheme,
                    suggestionLimit = suggestionLimit,
                    historyLimit = historyLimit,
                    totalWords = totalWords,
                    onSelectTheme = viewModel::setTheme,
                    onSetSuggestionLimit = viewModel::setSuggestionLimit,
                    onSetHistoryLimit = viewModel::setHistoryLimit,
                    modifier = Modifier.padding(innerPadding)
                )
            }
        }
    }
}
