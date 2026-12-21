package com.haris.urdudictionary.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import com.haris.urdudictionary.data.db.WordEntry
import com.haris.urdudictionary.ui.components.SearchBarWithVoice
import com.haris.urdudictionary.ui.components.SuggestionList
import com.haris.urdudictionary.ui.components.WordDetailCard

@Composable
fun LookupScreen(
    query: String,
    isSeeding: Boolean,
    seedingLoadedCount: Int,
    suggestions: List<WordEntry>,
    selectedWord: WordEntry?,
    isBookmarked: Boolean,
    onQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSearchSubmit: () -> Unit,
    onVoiceSearchClick: () -> Unit,
    onSelectWord: (WordEntry) -> Unit,
    onToggleBookmark: () -> Unit,
    onSpeakEnglish: (String) -> Unit,
    onSpeakUrdu: (String) -> Unit,
    onCopyText: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val trimmed = query.trim()
    val showSuggestions = trimmed.isNotEmpty() &&
        (selectedWord == null || !selectedWord.english.equals(trimmed, ignoreCase = true))

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        SearchBarWithVoice(
            query = query,
            onQueryChange = onQueryChange,
            onClear = onClearSearch,
            onSearchSubmit = {
                keyboard?.hide()
                onSearchSubmit()
            },
            onVoiceSearchClick = onVoiceSearchClick
        )

        Spacer(modifier = Modifier.height(12.dp))

        when {
            isSeeding -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(12.dp))
                        val progressText = if (seedingLoadedCount > 0) {
                            "Preparing offline dictionary… (${"%,d".format(seedingLoadedCount)} words)"
                        } else {
                            "Preparing offline dictionary…"
                        }
                        Text(progressText)
                    }
                }
            }

            showSuggestions -> {
                SuggestionList(
                    query = trimmed,
                    items = suggestions,
                    onSelect = { word ->
                        keyboard?.hide()
                        onSelectWord(word)
                    }
                )
            }

            selectedWord != null -> {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    WordDetailCard(
                        word = selectedWord,
                        isBookmarked = isBookmarked,
                        onToggleBookmark = onToggleBookmark,
                        onSpeakEnglish = onSpeakEnglish,
                        onSpeakUrdu = onSpeakUrdu,
                        onCopyText = onCopyText
                    )
                }
            }

            else -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Search English or Urdu words offline",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
