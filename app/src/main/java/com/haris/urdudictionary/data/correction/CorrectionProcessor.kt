package com.haris.urdudictionary.data.correction

import kotlinx.coroutines.CancellationException

fun interface DictionaryAiProvider {
    suspend fun correctBatch(entries: List<DictionaryRecord>, repairInstruction: String?): String
}

class CorrectionProcessor(
    private val provider: DictionaryAiProvider,
    private val parseResponse: (String, List<DictionaryRecord>) -> List<AiCorrection>
) {
    suspend fun processBatch(
        startIndex: Int,
        entries: List<DictionaryRecord>
    ): List<CorrectionResult> {
        require(entries.isNotEmpty())
        var repairInstruction: String? = null
        var lastFailure: Throwable? = null

        repeat(MAX_ATTEMPTS) { attempt ->
            try {
                val response = provider.correctBatch(entries, repairInstruction)
                val corrections = parseResponse(response, entries)
                require(corrections.size == entries.size) {
                    "AI response contained ${corrections.size} records for ${entries.size} inputs."
                }
                return entries.mapIndexed { offset, original ->
                    val correction = corrections[offset]
                    val emptyMeaning = correction.record.urdu.isBlank()
                    val uncertain = correction.needsReview ||
                        correction.confidence < REVIEW_CONFIDENCE_THRESHOLD ||
                        emptyMeaning
                    CorrectionResult(
                        index = startIndex + offset,
                        original = original,
                        corrected = correction.record.copy(english = original.english),
                        status = if (uncertain) ReviewStatus.NEEDS_REVIEW else ReviewStatus.CORRECTED,
                        confidence = correction.confidence.coerceIn(0.0, 1.0),
                        note = correction.note
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                lastFailure = failure
                if (attempt < MAX_ATTEMPTS - 1) {
                    repairInstruction = "Your previous response was invalid: ${failure.message}. " +
                        "Return a single valid JSON array with exactly ${entries.size} objects, " +
                        "in input order, and all required fields."
                }
            }
        }

        val note = lastFailure?.message ?: "The AI response could not be validated."
        return entries.mapIndexed { offset, original ->
            CorrectionResult(
                index = startIndex + offset,
                original = original,
                corrected = original,
                status = ReviewStatus.FAILED,
                confidence = 0.0,
                note = note
            )
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 2
        const val REVIEW_CONFIDENCE_THRESHOLD = 0.65
    }
}
