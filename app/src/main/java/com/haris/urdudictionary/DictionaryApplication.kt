package com.haris.urdudictionary

import android.app.Application
import com.haris.urdudictionary.data.DictionaryRepository
import com.haris.urdudictionary.data.db.DictionaryDatabase
import com.haris.urdudictionary.data.prefs.ThemePreferences

class DictionaryApplication : Application() {
    val database: DictionaryDatabase by lazy { DictionaryDatabase.getInstance(this) }
    val repository: DictionaryRepository by lazy { DictionaryRepository(database.dictionaryDao()) }
    val themePreferences: ThemePreferences by lazy { ThemePreferences(this) }
}
