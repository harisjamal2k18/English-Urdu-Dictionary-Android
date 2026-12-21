package com.haris.urdudictionary.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.haris.urdudictionary.DictionaryApplication
import com.haris.urdudictionary.data.db.BookmarkEntry
import com.haris.urdudictionary.data.db.HistoryEntry
import com.haris.urdudictionary.data.db.WordEntry
import com.haris.urdudictionary.data.prefs.AppThemeOption
import com.haris.urdudictionary.data.seed.SeedImporter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class DictionaryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DictionaryApplication
    private val repository = app.repository
    private val prefs = app.themePreferences

    private val _isSeeding = MutableStateFlow(true)
    val isSeeding: StateFlow<Boolean> = _isSeeding.asStateFlow()

    private val _seedingLoadedCount = MutableStateFlow(0)
    val seedingLoadedCount: StateFlow<Int> = _seedingLoadedCount.asStateFlow()

    private val _totalWords = MutableStateFlow(0)
    val totalWords: StateFlow<Int> = _totalWords.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedWord = MutableStateFlow<WordEntry?>(null)
    val selectedWord: StateFlow<WordEntry?> = _selectedWord.asStateFlow()

    private val _historyAlphabetical = MutableStateFlow(false)
    val historyAlphabetical: StateFlow<Boolean> = _historyAlphabetical.asStateFlow()

    private val _bookmarksAlphabetical = MutableStateFlow(false)
    val bookmarksAlphabetical: StateFlow<Boolean> = _bookmarksAlphabetical.asStateFlow()

    val selectedTheme: StateFlow<AppThemeOption> = prefs.selectedTheme
    val historyLimit: StateFlow<Int> = prefs.historyLimit
    val suggestionLimit: StateFlow<Int> = prefs.suggestionLimit

    val suggestions: StateFlow<List<WordEntry>> = combine(
        _searchQuery.debounce(80L).map { it.trim() }.distinctUntilChanged(),
        suggestionLimit,
        _isSeeding
    ) { query, limit, seeding ->
        Triple(query, limit, seeding)
    }.flatMapLatest { (query, limit, seeding) ->
        if (seeding || query.isEmpty()) {
            flowOf(emptyList())
        } else {
            kotlinx.coroutines.flow.flow {
                emit(repository.searchSuggestions(query, limit))
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val isSelectedWordBookmarked: StateFlow<Boolean> = _selectedWord
        .flatMapLatest { word ->
            if (word == null) flowOf(false) else repository.observeIsBookmarked(word.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val historyItems: StateFlow<List<HistoryEntry>> = combine(
        _historyAlphabetical,
        historyLimit
    ) { alphabetical, limit -> alphabetical to limit }
        .flatMapLatest { (alphabetical, limit) ->
            repository.observeHistory(sortAlphabetical = alphabetical, limit = limit)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val bookmarkItems: StateFlow<List<BookmarkEntry>> = _bookmarksAlphabetical
        .flatMapLatest { alphabetical -> repository.observeBookmarks(sortAlphabetical = alphabetical) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            SeedImporter.ensureSeeded(app, app.database) { loaded ->
                _seedingLoadedCount.value = loaded
            }
            _totalWords.value = repository.getWordCount()
            _isSeeding.value = false
        }
    }

    fun onQueryChange(newQuery: String) {
        _searchQuery.value = newQuery
    }

    fun clearSearch() {
        _searchQuery.value = ""
        _selectedWord.value = null
    }

    fun selectWord(word: WordEntry, updateQuery: Boolean = true) {
        _selectedWord.value = word
        if (updateQuery) {
            _searchQuery.value = word.english
        }
        viewModelScope.launch {
            repository.recordLookup(word)
        }
    }

    fun openWordById(wordId: Long) {
        viewModelScope.launch {
            val word = repository.getWordById(wordId) ?: return@launch
            selectWord(word, updateQuery = true)
        }
    }

    fun pickRandomWord() {
        viewModelScope.launch {
            val word = repository.getRandomWord() ?: return@launch
            selectWord(word, updateQuery = true)
        }
    }

    fun submitCurrentQuery() {
        val current = _searchQuery.value.trim()
        if (current.isEmpty()) return
        viewModelScope.launch {
            val hits = repository.searchSuggestions(current, limit = 1)
            hits.firstOrNull()?.let { selectWord(it, updateQuery = true) }
        }
    }

    fun toggleBookmarkForSelected() {
        val word = _selectedWord.value ?: return
        val currentlyBookmarked = isSelectedWordBookmarked.value
        viewModelScope.launch {
            repository.toggleBookmark(word, currentlyBookmarked)
        }
    }

    fun toggleHistorySort() {
        _historyAlphabetical.value = !_historyAlphabetical.value
    }

    fun removeHistoryItem(wordId: Long) {
        viewModelScope.launch { repository.removeHistoryItem(wordId) }
    }

    fun clearHistory() {
        viewModelScope.launch { repository.clearHistory() }
    }

    fun toggleBookmarksSort() {
        _bookmarksAlphabetical.value = !_bookmarksAlphabetical.value
    }

    fun removeBookmark(wordId: Long) {
        viewModelScope.launch { repository.removeBookmark(wordId) }
    }

    fun setTheme(option: AppThemeOption) = prefs.setTheme(option)

    fun setHistoryLimit(limit: Int) = prefs.setHistoryLimit(limit)

    fun setSuggestionLimit(limit: Int) = prefs.setSuggestionLimit(limit)
}
