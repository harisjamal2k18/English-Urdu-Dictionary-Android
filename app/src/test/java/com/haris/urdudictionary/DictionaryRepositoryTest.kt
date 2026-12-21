package com.haris.urdudictionary

import com.haris.urdudictionary.data.DictionaryRepository
import com.haris.urdudictionary.data.db.BookmarkEntry
import com.haris.urdudictionary.data.db.DictionaryDao
import com.haris.urdudictionary.data.db.HistoryEntry
import com.haris.urdudictionary.data.db.WordEntry
import com.haris.urdudictionary.data.db.WordIdKey
import com.haris.urdudictionary.data.seed.SeedImporter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DictionaryRepositoryTest {

    @Test
    fun buildSafeFtsQuery_sanitizesPunctuationAndHandlesUrdu() {
        assertNull(DictionaryRepository.buildSafeFtsQuery("   "))
        assertNull(DictionaryRepository.buildSafeFtsQuery("---***"))
        assertEquals("book*", DictionaryRepository.buildSafeFtsQuery("book"))
        assertEquals("well* being*", DictionaryRepository.buildSafeFtsQuery("well-being!"))
        assertEquals("کتاب*", DictionaryRepository.buildSafeFtsQuery("کتاب"))
    }

    @Test
    fun searchSuggestions_mergesPrefixAndFtsWithoutDuplicates() = runTest {
        val dao = FakeDictionaryDao(
            listOf(
                WordEntry(id = 1, english = "book", urdu = "کتاب", transliteration = "kitaab", partOfSpeech = "noun"),
                WordEntry(id = 2, english = "bookmark", urdu = "نشان", transliteration = "nishaan", partOfSpeech = "noun"),
                WordEntry(id = 3, english = "library", urdu = "کتب خانہ", transliteration = "kutub khana", partOfSpeech = "noun", synonyms = "book collection")
            )
        )
        val repo = DictionaryRepository(dao)

        val hits = repo.searchSuggestions("book", limit = 10)
        assertEquals(listOf(1L, 2L, 3L), hits.map { it.id })
    }

    @Test
    fun searchSuggestions_matchesPluralAndInflectedForms() = runTest {
        val dao = FakeDictionaryDao(
            listOf(
                WordEntry(id = 10, english = "demon", urdu = "شیطان، عفریت", transliteration = "shaitan, ifreet", partOfSpeech = "noun"),
                WordEntry(id = 11, english = "celebration", urdu = "جشن، تقریب", transliteration = "jashn, taqreeb", partOfSpeech = "noun"),
                WordEntry(id = 12, english = "city", urdu = "شہر", transliteration = "shehar", partOfSpeech = "noun")
            )
        )
        val repo = DictionaryRepository(dao)

        assertEquals(listOf(10L), repo.searchSuggestions("Demons", limit = 5).map { it.id })
        assertEquals(listOf(11L), repo.searchSuggestions("celebrations", limit = 5).map { it.id })
        assertEquals(listOf(12L), repo.searchSuggestions("cities", limit = 5).map { it.id })
    }

    @Test
    fun recordLookup_deduplicatesAndOrdersHistory() = runTest {
        var now = 100L
        val dao = FakeDictionaryDao(
            listOf(
                WordEntry(id = 1, english = "apple", urdu = "سیب", transliteration = "seb", partOfSpeech = "noun"),
                WordEntry(id = 2, english = "book", urdu = "کتاب", transliteration = "kitaab", partOfSpeech = "noun")
            )
        )
        val repo = DictionaryRepository(dao, clock = { now++ })

        repo.recordLookup(dao.getWordById(2)!!)
        repo.recordLookup(dao.getWordById(1)!!)
        repo.recordLookup(dao.getWordById(2)!!)

        val byTime = repo.observeHistory(sortAlphabetical = false, limit = 10).first()
        assertEquals(listOf("book", "apple"), byTime.map { it.english })

        val byAlpha = repo.observeHistory(sortAlphabetical = true, limit = 10).first()
        assertEquals(listOf("apple", "book"), byAlpha.map { it.english })
    }

    @Test
    fun toggleBookmark_addsAndRemovesCleanly() = runTest {
        val word = WordEntry(id = 7, english = "peace", urdu = "امن", transliteration = "aman", partOfSpeech = "noun")
        val dao = FakeDictionaryDao(listOf(word))
        val repo = DictionaryRepository(dao, clock = { 500L })

        assertFalse(repo.observeIsBookmarked(7).first())
        repo.toggleBookmark(word, currentlyBookmarked = false)
        assertTrue(repo.observeIsBookmarked(7).first())
        assertEquals(1, repo.observeBookmarks(sortAlphabetical = false).first().size)

        repo.toggleBookmark(word, currentlyBookmarked = true)
        assertFalse(repo.observeIsBookmarked(7).first())
        assertTrue(repo.observeBookmarks(sortAlphabetical = false).first().isEmpty())
    }

    @Test
    fun seedSha256_detectsContentChangesDeterministically() {
        val hashA1 = SeedImporter.sha256Hex("[]".toByteArray(Charsets.UTF_8))
        val hashA2 = SeedImporter.sha256Hex("[]".toByteArray(Charsets.UTF_8))
        val hashB = SeedImporter.sha256Hex("[{\"english\":\"book\"}]".toByteArray(Charsets.UTF_8))

        assertEquals(64, hashA1.length)
        assertEquals(hashA1, hashA2)
        assertFalse(hashA1 == hashB)

        val largePayload = ("abcdefghij".repeat(4_000)).toByteArray(Charsets.UTF_8)
        assertEquals(
            SeedImporter.sha256Hex(largePayload),
            SeedImporter.sha256Hex(largePayload.inputStream())
        )
    }

    @Test
    fun seedCandidateSelection_prefersRealTranslationOverReviewNeeded() {
        val reviewFirst = SeedImporter.encodeCandidateIndex(index = 0, isReviewNeeded = true)
        assertEquals(0, SeedImporter.decodeCandidateIndex(reviewFirst))
        assertTrue(SeedImporter.shouldReplaceCandidate(null, newIsReviewNeeded = true))
        assertTrue(SeedImporter.shouldReplaceCandidate(reviewFirst, newIsReviewNeeded = false))

        val realFirst = SeedImporter.encodeCandidateIndex(index = 5, isReviewNeeded = false)
        assertEquals(5, SeedImporter.decodeCandidateIndex(realFirst))
        assertFalse(SeedImporter.shouldReplaceCandidate(realFirst, newIsReviewNeeded = true))
        assertTrue(SeedImporter.shouldReplaceCandidate(realFirst, newIsReviewNeeded = false))
    }

    private class FakeDictionaryDao(initialWords: List<WordEntry>) : DictionaryDao {
        private val words = initialWords.toMutableList()
        private val history = MutableStateFlow<List<HistoryEntry>>(emptyList())
        private val bookmarks = MutableStateFlow<List<BookmarkEntry>>(emptyList())

        override suspend fun countWords(): Int = words.size

        override suspend fun getAllEnglishLowercase(): List<String> = words.map { it.english.lowercase() }

        override suspend fun getAllIdAndEnglishLowercase(): List<WordIdKey> =
            words.map { WordIdKey(id = it.id, englishLower = it.english.lowercase()) }

        override suspend fun insertWords(words: List<WordEntry>) {
            this.words.addAll(words)
        }

        override suspend fun updateWords(words: List<WordEntry>) {
            for (updated in words) {
                val idx = this.words.indexOfFirst { it.id == updated.id }
                if (idx >= 0) this.words[idx] = updated
            }
        }

        override suspend fun deleteWordsByIds(ids: List<Long>) {
            val idSet = ids.toHashSet()
            this.words.removeAll { it.id in idSet }
        }

        override suspend fun syncHistoryUrduFromWords() = Unit

        override suspend fun syncBookmarkUrduFromWords() = Unit

        override suspend fun getWordById(id: Long): WordEntry? = words.firstOrNull { it.id == id }

        override suspend fun getRandomWord(): WordEntry? = words.firstOrNull()

        override suspend fun searchPrefix(prefix: String, limit: Int): List<WordEntry> {
            val lower = prefix.lowercase()
            return words.filter {
                it.english.lowercase().startsWith(lower) ||
                    it.urdu.startsWith(prefix) ||
                    it.transliteration.lowercase().startsWith(lower)
            }.take(limit)
        }

        override suspend fun searchFts(ftsQuery: String, limit: Int): List<WordEntry> {
            val token = ftsQuery.removeSuffix("*").lowercase()
            return words.filter {
                it.english.lowercase().contains(token) ||
                    it.urdu.contains(token) ||
                    it.transliteration.lowercase().contains(token) ||
                    it.synonyms.lowercase().contains(token)
            }.take(limit)
        }

        override suspend fun getSampleWords(limit: Int): List<WordEntry> = words.take(limit)

        override suspend fun upsertHistory(entry: HistoryEntry) {
            history.value = history.value.filterNot { it.wordId == entry.wordId } + entry
        }

        override fun observeHistoryByTime(limit: Int): Flow<List<HistoryEntry>> =
            history.map { list -> list.sortedByDescending { it.searchedAt }.take(limit) }

        override fun observeHistoryAlphabetical(limit: Int): Flow<List<HistoryEntry>> =
            history.map { list -> list.sortedBy { it.english.lowercase() }.take(limit) }

        override suspend fun deleteHistoryItem(wordId: Long) {
            history.value = history.value.filterNot { it.wordId == wordId }
        }

        override suspend fun clearHistory() {
            history.value = emptyList()
        }

        override suspend fun upsertBookmark(entry: BookmarkEntry) {
            bookmarks.value = bookmarks.value.filterNot { it.wordId == entry.wordId } + entry
        }

        override suspend fun deleteBookmark(wordId: Long) {
            bookmarks.value = bookmarks.value.filterNot { it.wordId == wordId }
        }

        override fun observeIsBookmarked(wordId: Long): Flow<Boolean> =
            bookmarks.map { list -> list.any { it.wordId == wordId } }

        override fun observeBookmarksByTime(): Flow<List<BookmarkEntry>> =
            bookmarks.map { list -> list.sortedByDescending { it.createdAt } }

        override fun observeBookmarksAlphabetical(): Flow<List<BookmarkEntry>> =
            bookmarks.map { list -> list.sortedBy { it.english.lowercase() } }
    }
}
