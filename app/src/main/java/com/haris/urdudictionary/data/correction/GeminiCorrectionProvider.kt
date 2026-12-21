package com.haris.urdudictionary.data.correction

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.net.HttpURLConnection
import java.net.URL

class GeminiCorrectionProvider(
    private val apiKey: String,
    private val model: String = DEFAULT_MODEL
) : DictionaryAiProvider {
    override suspend fun correctBatch(
        entries: List<DictionaryRecord>,
        repairInstruction: String?
    ): String = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "Add a Gemini API key in correction settings." }
        require(model.matches(Regex("[A-Za-z0-9._-]+"))) { "The Gemini model name is invalid." }

        val prompt = buildString {
            append(
                "You are a careful English-to-Pakistani-Urdu lexicographer. Correct each input " +
                    "independently; do not assume the existing translation is correct. Return only " +
                    "a JSON array in the same order. Every object must contain exactly the seven " +
                    "dictionary fields english, urdu, transliteration, partOfSpeech, synonyms, " +
                    "exampleEn, exampleUr, plus confidence (number 0..1), needsReview (boolean), " +
                    "and note (string). Use natural Pakistani Urdu script in urdu and exampleUr; " +
                    "Roman Urdu only in transliteration. For grammatical words explain their " +
                    "function. Include common meanings separated clearly. Do not invent uncertain " +
                    "meanings or synonyms; mark uncertain or rare/technical terms needsReview=true. " +
                    "Keep each english value exactly as supplied. Never claim verification."
            )
            if (!repairInstruction.isNullOrBlank()) {
                append("\nRepair instruction: ").append(repairInstruction)
            }
            append("\nInput records:\n")
            append(recordsToJson(entries).toString())
        }
        val body = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", prompt))
                    )
                )
            )
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))

        val connection = URL(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        ).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val statusCode = connection.responseCode
            if (statusCode !in 200..299) {
                connection.errorStream?.close()
                throw IllegalStateException("Gemini request failed with HTTP $statusCode.")
            }
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            JSONObject(response)
                .getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash"
        private const val CONNECT_TIMEOUT_MILLIS = 20_000
        private const val READ_TIMEOUT_MILLIS = 90_000

        fun parseCorrectionResponse(
            response: String,
            expected: List<DictionaryRecord>
        ): List<AiCorrection> {
            val root = JSONTokener(response.trim()).nextValue()
            if (root !is JSONArray) throw JSONException("Response must be a JSON array.")
            if (root.length() != expected.size) {
                throw JSONException("Response array length does not match the batch.")
            }
            return expected.mapIndexed { index, original ->
                val item = root.optJSONObject(index)
                    ?: throw JSONException("Record ${index + 1} must be a JSON object.")
                val values = REQUIRED_FIELDS.map { field ->
                    if (!item.has(field) || item.isNull(field) || item.opt(field) !is String) {
                        throw JSONException("Record ${index + 1} has an invalid '$field' field.")
                    }
                    item.getString(field)
                }
                if (!values[0].equals(original.english, ignoreCase = true)) {
                    throw JSONException("Record ${index + 1} does not match its input English word.")
                }
                val confidenceValue = item.opt("confidence")
                val confidence = when (confidenceValue) {
                    is Number -> confidenceValue.toDouble()
                    else -> 0.5
                }
                if (!confidence.isFinite() || confidence !in 0.0..1.0) {
                    throw JSONException("Record ${index + 1} has an invalid confidence score.")
                }
                val needsReviewValue = item.opt("needsReview")
                if (needsReviewValue != null && needsReviewValue !is Boolean) {
                    throw JSONException("Record ${index + 1} has an invalid needsReview flag.")
                }
                val noteValue = item.opt("note")
                if (noteValue != null && noteValue !is String) {
                    throw JSONException("Record ${index + 1} has an invalid note.")
                }
                AiCorrection(
                    record = DictionaryRecord(
                        english = original.english,
                        urdu = values[1],
                        transliteration = values[2],
                        partOfSpeech = values[3],
                        synonyms = values[4],
                        exampleEn = values[5],
                        exampleUr = values[6]
                    ),
                    confidence = confidence,
                    needsReview = needsReviewValue as? Boolean ?: false,
                    note = noteValue as? String ?: ""
                )
            }
        }

        fun recordsToJson(records: List<DictionaryRecord>): JSONArray =
            JSONArray().apply {
                records.forEach { record ->
                    put(JSONObject().apply {
                        REQUIRED_FIELDS.forEachIndexed { index, field ->
                            put(field, record.fields()[index])
                        }
                    })
                }
            }

        val REQUIRED_FIELDS = listOf(
            "english",
            "urdu",
            "transliteration",
            "partOfSpeech",
            "synonyms",
            "exampleEn",
            "exampleUr"
        )
    }
}
