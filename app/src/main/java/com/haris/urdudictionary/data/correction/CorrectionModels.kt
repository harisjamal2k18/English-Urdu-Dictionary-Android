package com.haris.urdudictionary.data.correction

data class DictionaryRecord(
    val english: String,
    val urdu: String,
    val transliteration: String,
    val partOfSpeech: String,
    val synonyms: String,
    val exampleEn: String,
    val exampleUr: String
) {
    fun fields(): List<String> = listOf(
        english,
        urdu,
        transliteration,
        partOfSpeech,
        synonyms,
        exampleEn,
        exampleUr
    )
}

enum class ReviewStatus {
    PENDING,
    CORRECTED,
    VERIFIED,
    NEEDS_REVIEW,
    FAILED
}

data class CorrectionResult(
    val index: Int,
    val original: DictionaryRecord,
    val corrected: DictionaryRecord,
    val status: ReviewStatus,
    val confidence: Double,
    val note: String = ""
)

data class AiCorrection(
    val record: DictionaryRecord,
    val confidence: Double,
    val needsReview: Boolean,
    val note: String
)

data class CorrectionProgress(
    val sourceName: String = "",
    val total: Int = 0,
    val processed: Int = 0,
    val corrected: Int = 0,
    val verified: Int = 0,
    val needsReview: Int = 0,
    val failed: Int = 0,
    val batchSize: Int = 20,
    val running: Boolean = false,
    val paused: Boolean = false,
    val samplePassed: Boolean = false,
    val elapsedMillis: Long = 0L,
    val message: String = ""
) {
    val percent: Int
        get() = if (total == 0) 0 else (processed * 100 / total).coerceIn(0, 100)

    val remainingMillis: Long
        get() = if (processed == 0) 0L else {
            (elapsedMillis.toDouble() / processed * (total - processed)).toLong().coerceAtLeast(0L)
        }
}

data class ImportAudit(
    val recordCount: Int,
    val duplicateEnglish: Int,
    val missingEnglish: Int,
    val sourceName: String
)

data class SampleAudit(
    val total: Int,
    val corrected: Int,
    val needsReview: Int,
    val failed: Int,
    val passed: Boolean
)
