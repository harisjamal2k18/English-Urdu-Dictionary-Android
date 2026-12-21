package com.haris.urdudictionary.data.seed

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import androidx.room.withTransaction
import com.haris.urdudictionary.data.db.DictionaryDatabase
import com.haris.urdudictionary.data.db.WordEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.security.MessageDigest

object SeedImporter {
    private const val SEED_ASSET_FILE = "dictionary_seed.json"
    private const val SEED_PREFS = "urdu_dictionary_seed_prefs"
    private const val KEY_SEED_HASH = "seed_sha256"
    private const val HASH_BUFFER_BYTES = 16 * 1024
    private const val INSERT_BATCH_SIZE = 2_000
    private const val DELETE_BATCH_SIZE = 500
    private const val REVIEW_NEEDED_PREFIX = "REVIEW_NEEDED"

    suspend fun ensureSeeded(
        context: Context,
        database: DictionaryDatabase,
        onProgress: (Int) -> Unit = {}
    ) {
        withContext(Dispatchers.IO) {
            val prefs = context.getSharedPreferences(SEED_PREFS, Context.MODE_PRIVATE)
            val currentHash = context.assets.open(SEED_ASSET_FILE).use { sha256Hex(it) }
            val savedHash = prefs.getString(KEY_SEED_HASH, null)
            val dao = database.dictionaryDao()
            val currentCount = dao.countWords()
            if (currentCount > 0 && savedHash == currentHash) return@withContext

            val bestIndexByEnglish = context.assets.open(SEED_ASSET_FILE).use { assetStream ->
                indexBestSeedEntries(assetStream)
            }

            database.withTransaction {
                val existingIdsByEnglish = HashMap<String, Long>()
                val idsToDelete = ArrayList<Long>()
                if (currentCount > 0) {
                    for (row in dao.getAllIdAndEnglishLowercase()) {
                        if (row.englishLower !in bestIndexByEnglish) {
                            idsToDelete.add(row.id)
                        } else {
                            val prevId = existingIdsByEnglish.putIfAbsent(row.englishLower, row.id)
                            if (prevId != null) {
                                idsToDelete.add(row.id)
                            }
                        }
                    }
                    for (chunk in idsToDelete.chunked(DELETE_BATCH_SIZE)) {
                        dao.deleteWordsByIds(chunk)
                    }
                }

                var processed = 0
                context.assets.open(SEED_ASSET_FILE).use { assetStream ->
                    streamSelectedSeedBatches(
                        inputStream = assetStream,
                        bestIndexByEnglish = bestIndexByEnglish,
                        batchSize = INSERT_BATCH_SIZE
                    ) { batch ->
                        if (existingIdsByEnglish.isEmpty()) {
                            dao.insertWords(batch)
                        } else {
                            val toInsert = ArrayList<WordEntry>()
                            val toUpdate = ArrayList<WordEntry>()
                            for (entry in batch) {
                                val existingId = existingIdsByEnglish[entry.english.lowercase()]
                                if (existingId != null) {
                                    toUpdate.add(entry.copy(id = existingId))
                                } else {
                                    toInsert.add(entry)
                                }
                            }
                            if (toUpdate.isNotEmpty()) dao.updateWords(toUpdate)
                            if (toInsert.isNotEmpty()) dao.insertWords(toInsert)
                        }
                        processed += batch.size
                        onProgress(processed)
                    }
                }

                if (existingIdsByEnglish.isNotEmpty()) {
                    dao.syncHistoryUrduFromWords()
                    dao.syncBookmarkUrduFromWords()
                }
            }
            prefs.edit().putString(KEY_SEED_HASH, currentHash).apply()
        }
    }

    internal fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    internal fun sha256Hex(inputStream: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(HASH_BUFFER_BYTES)
        while (true) {
            val read = inputStream.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    internal fun encodeCandidateIndex(index: Int, isReviewNeeded: Boolean): Int {
        return if (isReviewNeeded) -(index + 1) else index
    }

    internal fun decodeCandidateIndex(encoded: Int): Int {
        return if (encoded < 0) -(encoded + 1) else encoded
    }

    internal fun shouldReplaceCandidate(prevEncoded: Int?, newIsReviewNeeded: Boolean): Boolean {
        if (prevEncoded == null) return true
        val prevIsReview = prevEncoded < 0
        return !newIsReviewNeeded || prevIsReview
    }

    private fun indexBestSeedEntries(inputStream: InputStream): Map<String, Int> {
        val bestByEnglish = HashMap<String, Int>(140_000)
        JsonReader(InputStreamReader(BufferedInputStream(inputStream, HASH_BUFFER_BYTES), Charsets.UTF_8)).use { reader ->
            reader.beginArray()
            var index = 0
            while (reader.hasNext()) {
                if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                    reader.skipValue()
                    index++
                    continue
                }
                reader.beginObject()
                var english = ""
                var urdu = ""
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "english" -> english = nextStringOrEmpty(reader).trim()
                        "urdu" -> urdu = nextStringOrEmpty(reader).trim()
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()

                if (english.isNotEmpty() && urdu.isNotEmpty()) {
                    val key = english.lowercase()
                    val isReview = urdu.startsWith(REVIEW_NEEDED_PREFIX)
                    if (shouldReplaceCandidate(bestByEnglish[key], isReview)) {
                        bestByEnglish[key] = encodeCandidateIndex(index, isReview)
                    }
                }
                index++
            }
            reader.endArray()
        }
        return bestByEnglish
    }

    private suspend fun streamSelectedSeedBatches(
        inputStream: InputStream,
        bestIndexByEnglish: Map<String, Int>,
        batchSize: Int = INSERT_BATCH_SIZE,
        onBatch: suspend (List<WordEntry>) -> Unit
    ) {
        JsonReader(InputStreamReader(BufferedInputStream(inputStream, HASH_BUFFER_BYTES), Charsets.UTF_8)).use { reader ->
            reader.beginArray()
            val batch = ArrayList<WordEntry>(batchSize)
            var index = 0
            while (reader.hasNext()) {
                val entry = readWordEntry(reader)
                if (entry != null) {
                    val encoded = bestIndexByEnglish[entry.english.lowercase()]
                    if (encoded != null && decodeCandidateIndex(encoded) == index) {
                        batch.add(entry)
                        if (batch.size >= batchSize) {
                            onBatch(batch.toList())
                            batch.clear()
                        }
                    }
                }
                index++
            }
            reader.endArray()
            if (batch.isNotEmpty()) {
                onBatch(batch.toList())
            }
        }
    }

    private fun readWordEntry(reader: JsonReader): WordEntry? {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue()
            return null
        }
        reader.beginObject()
        var english = ""
        var urdu = ""
        var transliteration = ""
        var partOfSpeech = ""
        var synonyms = ""
        var exampleEn = ""
        var exampleUr = ""
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "english" -> english = nextStringOrEmpty(reader).trim()
                "urdu" -> urdu = nextStringOrEmpty(reader).trim()
                "transliteration" -> transliteration = nextStringOrEmpty(reader).trim()
                "partOfSpeech" -> partOfSpeech = nextStringOrEmpty(reader).trim()
                "synonyms" -> synonyms = nextStringOrEmpty(reader).trim()
                "exampleEn" -> exampleEn = nextStringOrEmpty(reader).trim()
                "exampleUr" -> exampleUr = nextStringOrEmpty(reader).trim()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (english.isEmpty() || urdu.isEmpty()) return null
        return WordEntry(
            english = english,
            urdu = urdu,
            transliteration = transliteration,
            partOfSpeech = partOfSpeech,
            synonyms = synonyms,
            exampleEn = exampleEn,
            exampleUr = exampleUr
        )
    }

    private fun nextStringOrEmpty(reader: JsonReader): String {
        return when (reader.peek()) {
            JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
            JsonToken.BOOLEAN -> reader.nextBoolean().toString()
            JsonToken.NULL -> {
                reader.nextNull()
                ""
            }
            else -> {
                reader.skipValue()
                ""
            }
        }
    }
}
