package com.haris.urdudictionary.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class WordIdKey(
    val id: Long,
    val englishLower: String
)

@Dao
interface DictionaryDao {

    @Query("SELECT COUNT(*) FROM words")
    suspend fun countWords(): Int

    @Query("SELECT LOWER(english) FROM words")
    suspend fun getAllEnglishLowercase(): List<String>

    @Query("SELECT id, LOWER(english) AS englishLower FROM words")
    suspend fun getAllIdAndEnglishLowercase(): List<WordIdKey>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWords(words: List<WordEntry>)

    @Update
    suspend fun updateWords(words: List<WordEntry>)

    @Query("DELETE FROM words WHERE id IN (:ids)")
    suspend fun deleteWordsByIds(ids: List<Long>)

    @Query(
        """
        UPDATE history
        SET urdu = (SELECT urdu FROM words WHERE words.id = history.wordId)
        WHERE EXISTS (SELECT 1 FROM words WHERE words.id = history.wordId)
        """
    )
    suspend fun syncHistoryUrduFromWords()

    @Query(
        """
        UPDATE bookmarks
        SET urdu = (SELECT urdu FROM words WHERE words.id = bookmarks.wordId)
        WHERE EXISTS (SELECT 1 FROM words WHERE words.id = bookmarks.wordId)
        """
    )
    suspend fun syncBookmarkUrduFromWords()

    @Query("SELECT * FROM words WHERE id = :id LIMIT 1")
    suspend fun getWordById(id: Long): WordEntry?

    @Query("SELECT * FROM words ORDER BY RANDOM() LIMIT 1")
    suspend fun getRandomWord(): WordEntry?

    @Query(
        """
        SELECT * FROM words
        WHERE LOWER(english) LIKE LOWER(:prefix) || '%'
           OR urdu LIKE :prefix || '%'
           OR LOWER(transliteration) LIKE LOWER(:prefix) || '%'
        ORDER BY
            CASE
                WHEN LOWER(english) = LOWER(:prefix) THEN 0
                WHEN urdu = :prefix THEN 0
                WHEN LOWER(english) LIKE LOWER(:prefix) || '%' THEN 1
                WHEN urdu LIKE :prefix || '%' THEN 1
                ELSE 2
            END,
            LENGTH(english) ASC,
            english COLLATE NOCASE ASC
        LIMIT :limit
        """
    )
    suspend fun searchPrefix(prefix: String, limit: Int): List<WordEntry>

    @Query(
        """
        SELECT words.* FROM words
        JOIN words_fts ON words.id = words_fts.rowid
        WHERE words_fts MATCH :ftsQuery
        LIMIT :limit
        """
    )
    suspend fun searchFts(ftsQuery: String, limit: Int): List<WordEntry>

    @Query("SELECT * FROM words ORDER BY english COLLATE NOCASE ASC LIMIT :limit")
    suspend fun getSampleWords(limit: Int): List<WordEntry>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHistory(entry: HistoryEntry)

    @Query("SELECT * FROM history ORDER BY searchedAt DESC LIMIT :limit")
    fun observeHistoryByTime(limit: Int): Flow<List<HistoryEntry>>

    @Query("SELECT * FROM history ORDER BY english COLLATE NOCASE ASC LIMIT :limit")
    fun observeHistoryAlphabetical(limit: Int): Flow<List<HistoryEntry>>

    @Query("DELETE FROM history WHERE wordId = :wordId")
    suspend fun deleteHistoryItem(wordId: Long)

    @Query("DELETE FROM history")
    suspend fun clearHistory()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBookmark(entry: BookmarkEntry)

    @Query("DELETE FROM bookmarks WHERE wordId = :wordId")
    suspend fun deleteBookmark(wordId: Long)

    @Query("SELECT EXISTS(SELECT 1 FROM bookmarks WHERE wordId = :wordId)")
    fun observeIsBookmarked(wordId: Long): Flow<Boolean>

    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    fun observeBookmarksByTime(): Flow<List<BookmarkEntry>>

    @Query("SELECT * FROM bookmarks ORDER BY english COLLATE NOCASE ASC")
    fun observeBookmarksAlphabetical(): Flow<List<BookmarkEntry>>
}
