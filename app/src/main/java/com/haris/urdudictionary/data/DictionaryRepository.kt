package com.haris.urdudictionary.data

import com.haris.urdudictionary.data.db.BookmarkEntry
import com.haris.urdudictionary.data.db.DictionaryDao
import com.haris.urdudictionary.data.db.HistoryEntry
import com.haris.urdudictionary.data.db.WordEntry
import kotlinx.coroutines.flow.Flow

class DictionaryRepository(
    private val dao: DictionaryDao,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    suspend fun getWordCount(): Int = dao.countWords()

    suspend fun getSampleWords(limit: Int = 12): List<WordEntry> = dao.getSampleWords(limit)

    suspend fun getWordById(id: Long): WordEntry? = dao.getWordById(id)

    suspend fun getRandomWord(): WordEntry? = dao.getRandomWord()

    /**
     * Combines indexed prefix lookup with sanitized FTS4 matching and English
     * inflection fallbacks (e.g. plurals like "demons" -> "demon") so suggestions
     * stay fast and immune to FTS punctuation syntax errors.
     */
    suspend fun searchSuggestions(rawQuery: String, limit: Int = 20): List<WordEntry> {
        val normalized = rawQuery.trim()
        if (normalized.isEmpty()) return emptyList()

        val seen = LinkedHashMap<Long, WordEntry>(limit)
        for (candidate in candidateQueryVariants(normalized)) {
            if (seen.size >= limit) break
            val remaining = limit - seen.size

            for (entry in dao.searchPrefix(candidate, remaining)) {
                seen.putIfAbsent(entry.id, entry)
            }
            if (seen.size >= limit) break

            val ftsQuery = buildSafeFtsQuery(candidate)
            if (ftsQuery != null) {
                val ftsHits = runCatching { dao.searchFts(ftsQuery, limit - seen.size) }
                    .getOrDefault(emptyList())
                for (entry in ftsHits) {
                    if (seen.size >= limit) break
                    seen.putIfAbsent(entry.id, entry)
                }
            }
        }
        return seen.values.toList()
    }

    suspend fun recordLookup(word: WordEntry) {
        dao.upsertHistory(
            HistoryEntry(
                wordId = word.id,
                english = word.english,
                urdu = word.urdu,
                searchedAt = clock()
            )
        )
    }

    fun observeHistory(sortAlphabetical: Boolean, limit: Int): Flow<List<HistoryEntry>> {
        return if (sortAlphabetical) {
            dao.observeHistoryAlphabetical(limit)
        } else {
            dao.observeHistoryByTime(limit)
        }
    }

    suspend fun removeHistoryItem(wordId: Long) = dao.deleteHistoryItem(wordId)

    suspend fun clearHistory() = dao.clearHistory()

    fun observeIsBookmarked(wordId: Long): Flow<Boolean> = dao.observeIsBookmarked(wordId)

    fun observeBookmarks(sortAlphabetical: Boolean): Flow<List<BookmarkEntry>> {
        return if (sortAlphabetical) {
            dao.observeBookmarksAlphabetical()
        } else {
            dao.observeBookmarksByTime()
        }
    }

    suspend fun toggleBookmark(word: WordEntry, currentlyBookmarked: Boolean) {
        if (currentlyBookmarked) {
            dao.deleteBookmark(word.id)
        } else {
            dao.upsertBookmark(
                BookmarkEntry(
                    wordId = word.id,
                    english = word.english,
                    urdu = word.urdu,
                    createdAt = clock()
                )
            )
        }
    }

    suspend fun removeBookmark(wordId: Long) = dao.deleteBookmark(wordId)

    companion object {
        private val TOKEN_SPLIT_REGEX = Regex("[^\\p{L}\\p{N}]+")

        fun buildSafeFtsQuery(rawQuery: String): String? {
            val tokens = rawQuery
                .trim()
                .split(TOKEN_SPLIT_REGEX)
                .filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return null
            return tokens.joinToString(" ") { "$it*" }
        }

        fun candidateQueryVariants(normalizedQuery: String): List<String> {
            val variants = linkedSetOf(normalizedQuery)
            val lower = normalizedQuery.lowercase()
            if (' ' in lower || lower.length < 3) return variants.toList()

            if (lower.endsWith("ies") && lower.length > 4) {
                variants.add(lower.dropLast(3) + "y")
            }
            if (lower.endsWith("ves") && lower.length > 4) {
                variants.add(lower.dropLast(3) + "f")
                variants.add(lower.dropLast(3) + "fe")
            }
            if (lower.endsWith("es") && lower.length > 3) {
                variants.add(lower.dropLast(2))
                variants.add(lower.dropLast(1))
            }
            if (lower.endsWith("s") && !lower.endsWith("ss") && lower.length > 2) {
                variants.add(lower.dropLast(1))
            }
            if (lower.endsWith("ing") && lower.length > 5) {
                val stem = lower.dropLast(3)
                variants.add(stem)
                variants.add(stem + "e")
                if (stem.length >= 2 && stem[stem.length - 1] == stem[stem.length - 2]) {
                    variants.add(stem.dropLast(1))
                }
            }
            if (lower.endsWith("ed") && lower.length > 4) {
                variants.add(lower.dropLast(2))
                variants.add(lower.dropLast(1))
            }
            return variants.toList()
        }
    }
}
