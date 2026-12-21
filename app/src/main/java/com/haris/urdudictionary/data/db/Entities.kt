package com.haris.urdudictionary.data.db

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "words",
    indices = [
        Index(value = ["english"]),
        Index(value = ["urdu"])
    ]
)
data class WordEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val english: String,
    val urdu: String,
    val transliteration: String,
    val partOfSpeech: String,
    val synonyms: String = "",
    val exampleEn: String = "",
    val exampleUr: String = ""
)

@Fts4(contentEntity = WordEntry::class)
@Entity(tableName = "words_fts")
data class WordEntryFts(
    val english: String,
    val urdu: String,
    val transliteration: String,
    val synonyms: String
)

@Entity(
    tableName = "history",
    indices = [Index(value = ["wordId"], unique = true)]
)
data class HistoryEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val wordId: Long,
    val english: String,
    val urdu: String,
    val searchedAt: Long
)

@Entity(tableName = "bookmarks")
data class BookmarkEntry(
    @PrimaryKey val wordId: Long,
    val english: String,
    val urdu: String,
    val createdAt: Long
)
