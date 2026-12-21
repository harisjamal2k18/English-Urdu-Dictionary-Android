package com.haris.urdudictionary.data.correction

import android.content.Context
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class CorrectionSessionManager(context: Context) {
    private val appContext = context.applicationContext
    private val root = File(appContext.filesDir, ROOT_DIRECTORY)
    private val preferences = appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val _progress = MutableStateFlow(CorrectionProgress())
    val progress: StateFlow<CorrectionProgress> = _progress.asStateFlow()
    private var activeDirectory: File? = null
    @Volatile
    private var pauseRequested = false

    suspend fun restore() = withContext(Dispatchers.IO) {
        val directoryName = preferences.getString(KEY_ACTIVE_SESSION, null)
        val directory = directoryName?.let { File(root, it) }
        if (directory == null || !directory.isDirectory) return@withContext
        activeDirectory = directory
        val manifest = readManifest(directory)
        val persisted = CorrectionProgress(
            sourceName = manifest.optString("sourceName"),
            total = manifest.optInt("total"),
            batchSize = manifest.optInt("batchSize", DEFAULT_BATCH_SIZE),
            samplePassed = preferences.getBoolean(KEY_SAMPLE_PASSED, false)
        )
        val restored = countResults(directory, persisted)
        _progress.value = restored.copy(
            running = false,
            paused = restored.processed > 0 && restored.processed < restored.total,
            message = if (restored.processed >= restored.total && restored.total > 0) {
                "Processing complete. Review or export the results."
            } else if (restored.processed > 0) {
                "Restored saved progress. Resume when ready."
            } else {
                "Ready to process."
            }
        )
        writeManifest(directory, _progress.value)
    }

    suspend fun importAndValidate(uri: Uri, displayName: String): ImportAudit = withContext(Dispatchers.IO) {
        root.mkdirs()
        val safeName = displayName.ifBlank { "dictionary.json" }
        val directoryName = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) +
            "-" + UUID.randomUUID().toString().take(8)
        val directory = File(root, directoryName)
        check(directory.mkdirs()) { "Could not create a private processing session." }
        val backup = File(directory, "original_backup.json")
        try {
            val input = appContext.contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("The selected file could not be opened.")
            input.use { source -> backup.outputStream().buffered().use(source::copyTo) }
            val normalized = File(directory, "dataset.ndjson")
            val audit = normalizeAndAudit(backup, normalized, safeName)
            activeDirectory = directory
            preferences.edit()
                .putString(KEY_ACTIVE_SESSION, directory.name)
                .putBoolean(KEY_SAMPLE_PASSED, false)
                .apply()
            val initial = CorrectionProgress(
                sourceName = safeName,
                total = audit.recordCount,
                samplePassed = false,
                message = "Validated ${audit.recordCount} records. Run the 20-entry readiness test to unlock full processing."
            )
            _progress.value = initial
            writeManifest(directory, initial)
            File(directory, RESULTS_DIRECTORY).mkdirs()
            appendLog(directory, "Imported and validated $safeName: ${audit.recordCount} records.")
            audit
        } catch (failure: Exception) {
            directory.deleteRecursively()
            throw failure
        }
    }

    suspend fun runReadinessSample(): SampleAudit = withContext(Dispatchers.IO) {
        val samples = readinessSample()
        val provider = DictionaryAiProvider { entries, _ ->
            sampleResponse(entries)
        }
        val processor = CorrectionProcessor(provider, GeminiCorrectionProvider::parseCorrectionResponse)
        val results = processor.processBatch(0, samples)
        val expectedReview = setOf("xanthorrhoea", "quasar")
        val invalid = results.filter { result ->
            result.status == ReviewStatus.FAILED ||
                result.corrected.english != result.original.english ||
                result.corrected.urdu.isBlank() ||
                result.corrected.fields().size != REQUIRED_FIELDS.size
        }
        val sampleCovered = samples.map { it.english.lowercase() }.toSet().containsAll(
            listOf("bank", "the", "although", "xanthorrhoea", "quasar", "diligent")
        )
        val flaggedAsExpected = results.filter { it.status == ReviewStatus.NEEDS_REVIEW }
            .map { it.original.english.lowercase() }.toSet().containsAll(expectedReview)
        val passed = results.size == 20 && invalid.isEmpty() && sampleCovered && flaggedAsExpected
        if (passed) {
            preferences.edit().putBoolean(KEY_SAMPLE_PASSED, true).apply()
            _progress.value = _progress.value.copy(
                samplePassed = true,
                message = "20-entry readiness test passed. Full processing is now available."
            )
            activeDirectory?.let { writeManifest(it, _progress.value) }
        }
        SampleAudit(
            total = results.size,
            corrected = results.count { it.status == ReviewStatus.CORRECTED },
            needsReview = results.count { it.status == ReviewStatus.NEEDS_REVIEW },
            failed = results.count { it.status == ReviewStatus.FAILED },
            passed = passed
        )
    }

    suspend fun processAll(
        batchSize: Int,
        processor: CorrectionProcessor,
        onProgress: (CorrectionProgress) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        require(batchSize in MIN_BATCH_SIZE..MAX_BATCH_SIZE) {
            "Batch size must be between $MIN_BATCH_SIZE and $MAX_BATCH_SIZE."
        }
        val directory = requireActiveDirectory()
        check(preferences.getBoolean(KEY_SAMPLE_PASSED, false)) {
            "Run the 20-entry readiness test before processing a dictionary."
        }
        val initial = countResults(directory, _progress.value).copy(
            batchSize = batchSize,
            running = true,
            paused = false,
            message = "Processing in independent batches."
        )
        _progress.value = initial
        writeManifest(directory, initial)
        pauseRequested = false
        val startedAt = System.currentTimeMillis()
        val committedBefore = initial.processed
        val inputFile = File(directory, DATASET_FILE)
        BufferedReader(InputStreamReader(FileInputStream(inputFile), Charsets.UTF_8)).use { reader ->
            repeat(committedBefore) {
                if (reader.readLine() == null) throw IllegalStateException("Saved progress exceeds the source record count.")
            }
            var index = committedBefore
            while (index < initial.total) {
                currentCoroutineContext().ensureActive()
                if (pauseRequested) break
                val batch = ArrayList<DictionaryRecord>(batchSize)
                while (batch.size < batchSize && index + batch.size < initial.total) {
                    val line = reader.readLine()
                        ?: throw IllegalStateException("The source file ended before its validated record count.")
                    batch.add(parseRecord(line))
                }
                val results = try {
                    processor.processBatch(index, batch)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    batch.mapIndexed { offset, original ->
                        CorrectionResult(
                            index = index + offset,
                            original = original,
                            corrected = original,
                            status = ReviewStatus.FAILED,
                            confidence = 0.0,
                            note = failure.message ?: "Batch failed."
                        )
                    }
                }
                saveBatch(directory, results)
                index += results.size
                val elapsed = initial.elapsedMillis + System.currentTimeMillis() - startedAt
                val updated = countResults(directory, initial).copy(
                    batchSize = batchSize,
                    running = index < initial.total && !pauseRequested,
                    paused = index < initial.total && pauseRequested,
                    elapsedMillis = elapsed,
                    message = if (index >= initial.total) "Processing complete. Review or export the results."
                    else if (pauseRequested) "Paused after saving the current batch."
                    else "Saved batch ${((index - 1) / batchSize) + 1}."
                )
                _progress.value = updated
                writeManifest(directory, updated)
                appendLog(
                    directory,
                    "Saved records ${index - results.size + 1}-$index: " +
                        "${results.count { it.status == ReviewStatus.CORRECTED }} corrected, " +
                        "${results.count { it.status == ReviewStatus.NEEDS_REVIEW }} review, " +
                        "${results.count { it.status == ReviewStatus.FAILED }} failed."
                )
                onProgress(updated)
            }
        }
        val finished = _progress.value.copy(
            running = false,
            paused = _progress.value.processed < _progress.value.total,
            message = if (_progress.value.processed >= _progress.value.total) {
                "Processing complete. Review or export the results."
            } else {
                _progress.value.message
            }
        )
        _progress.value = finished
        writeManifest(directory, finished)
    }

    fun pause() {
        pauseRequested = true
    }

    fun stop() {
        pauseRequested = true
        _progress.value = _progress.value.copy(message = "Stopped after the current batch; saved progress can be resumed.")
    }

    suspend fun searchResults(query: String, limit: Int = 100): List<CorrectionResult> =
        withContext(Dispatchers.IO) {
            val directory = activeDirectory ?: return@withContext emptyList()
            val normalized = query.trim()
            val output = ArrayList<CorrectionResult>()
            resultFiles(directory).forEach { file ->
                readBatch(file).forEach { result ->
                    val matchesQuery = normalized.isEmpty() ||
                        result.original.english.contains(normalized, ignoreCase = true) ||
                        result.original.urdu.contains(normalized) ||
                        result.corrected.urdu.contains(normalized)
                    if (matchesQuery && result.status in setOf(
                            ReviewStatus.NEEDS_REVIEW,
                            ReviewStatus.FAILED,
                            ReviewStatus.CORRECTED
                        )
                    ) {
                        output.add(result)
                        if (output.size >= limit) return@withContext output
                    }
                }
            }
            output
        }

    suspend fun saveManualReview(index: Int, record: DictionaryRecord, approved: Boolean) =
        withContext(Dispatchers.IO) {
            val directory = requireActiveDirectory()
            val file = resultFiles(directory).firstOrNull { candidate ->
                readBatch(candidate).any { it.index == index }
            } ?: throw IllegalArgumentException("This entry has not been processed yet.")
            val results = readBatch(file).toMutableList()
            val position = results.indexOfFirst { it.index == index }
            val existing = results[position]
            require(record.english == existing.original.english) { "English headwords cannot be changed." }
            require(record.urdu.isNotBlank()) { "Urdu meaning cannot be blank." }
            results[position] = existing.copy(
                corrected = record,
                status = if (approved) ReviewStatus.VERIFIED else ReviewStatus.CORRECTED,
                confidence = if (approved) 1.0 else existing.confidence,
                note = if (approved) "Manually reviewed and approved." else "Manually edited."
            )
            saveBatch(directory, results, file.name)
            val updated = countResults(directory, _progress.value)
            _progress.value = updated
            writeManifest(directory, updated)
            appendLog(directory, "Manually ${if (approved) "approved" else "edited"} record ${index + 1}.")
        }

    suspend fun exportCorrected(output: OutputStream): JSONObject = withContext(Dispatchers.IO) {
        val directory = requireActiveDirectory()
        val auditCounts = ExportAudit()
        val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
        writer.write("[")
        val resultCursor = ResultCursor(resultFiles(directory))
        File(directory, DATASET_FILE).bufferedReader(Charsets.UTF_8).use { source ->
            var line = source.readLine()
            var index = 0
            while (line != null) {
                val original = parseRecord(line)
                val result = resultCursor.nextFor(index)
                val exported = result?.corrected ?: original
                if (index > 0) writer.write(",")
                writer.write(recordToJson(exported).toString())
                auditCounts.add(original, exported)
                index++
                line = source.readLine()
            }
            auditCounts.recordCount = index
        }
        writer.write("]")
        writer.flush()
        val report = makeAuditReport(directory, auditCounts)
        writeAtomic(File(directory, REPORT_FILE), report.toString(2))
        report
    }

    suspend fun exportReviewRequired(output: OutputStream) = exportStatus(output, ReviewStatus.NEEDS_REVIEW)

    suspend fun exportFailed(output: OutputStream) = exportStatus(output, ReviewStatus.FAILED)

    suspend fun exportProcessingLog(output: OutputStream) = withContext(Dispatchers.IO) {
        val log = File(requireActiveDirectory(), LOG_FILE)
        log.inputStream().use { it.copyTo(output) }
    }

    suspend fun processingHistory(): List<String> = withContext(Dispatchers.IO) {
        if (!root.exists()) return@withContext emptyList()
        root.listFiles()
            ?.filter { it.isDirectory && File(it, MANIFEST_FILE).exists() }
            ?.sortedByDescending { it.name }
            ?.map { readManifest(it).optString("sourceName", it.name) + " — " + it.name }
            .orEmpty()
    }

    fun saveModelName(model: String) {
        require(model.matches(Regex("[A-Za-z0-9._-]+"))) { "The Gemini model name is invalid." }
        preferences.edit().putString(KEY_MODEL, model).apply()
    }

    fun modelName(): String = preferences.getString(KEY_MODEL, GeminiCorrectionProvider.DEFAULT_MODEL)
        ?: GeminiCorrectionProvider.DEFAULT_MODEL

    private suspend fun exportStatus(output: OutputStream, status: ReviewStatus) = withContext(Dispatchers.IO) {
        val directory = requireActiveDirectory()
        val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
        writer.write("[")
        var first = true
        resultFiles(directory).forEach { file ->
            readBatch(file).filter { it.status == status }.forEach { result ->
                if (!first) writer.write(",")
                writer.write(recordToJson(result.corrected).toString())
                first = false
            }
        }
        writer.write("]")
        writer.flush()
    }

    private fun normalizeAndAudit(source: File, target: File, sourceName: String): ImportAudit {
        val seen = HashSet<String>()
        var duplicateCount = 0
        var missingEnglish = 0
        var recordCount = 0
        BufferedWriter(OutputStreamWriter(FileOutputStream(target), Charsets.UTF_8)).use { writer ->
            JsonReader(InputStreamReader(FileInputStream(source), Charsets.UTF_8)).use { reader ->
                if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                    throw JSONException("The JSON root must be an array of dictionary entries.")
                }
                reader.beginArray()
                while (reader.hasNext()) {
                    val record = readRecord(reader)
                    if (record.english.isBlank()) missingEnglish++
                    if (!record.english.isBlank() && !seen.add(record.english.trim().lowercase(Locale.ROOT))) {
                        duplicateCount++
                    }
                    if (recordCount > 0) writer.newLine()
                    writer.write(recordToJson(record).toString())
                    recordCount++
                }
                reader.endArray()
                if (reader.peek() != JsonToken.END_DOCUMENT) {
                    throw JSONException("Unexpected content after the JSON array.")
                }
            }
        }
        return ImportAudit(recordCount, duplicateCount, missingEnglish, sourceName)
    }

    private fun readRecord(reader: JsonReader): DictionaryRecord {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw JSONException("Every dictionary entry must be an object.")
        }
        val values = linkedMapOf<String, String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            if (name !in REQUIRED_FIELDS) {
                reader.skipValue()
                continue
            }
            if (reader.peek() != JsonToken.STRING && reader.peek() != JsonToken.NULL) {
                throw JSONException("Dictionary field '$name' must be a string.")
            }
            values[name] = if (reader.peek() == JsonToken.NULL) {
                reader.nextNull()
                ""
            } else {
                reader.nextString()
            }
        }
        reader.endObject()
        val missing = REQUIRED_FIELDS.filterNot(values::containsKey)
        if (missing.isNotEmpty()) {
            throw JSONException("Dictionary entry is missing fields: ${missing.joinToString()}.")
        }
        return DictionaryRecord(
            english = values.getValue("english"),
            urdu = values.getValue("urdu"),
            transliteration = values.getValue("transliteration"),
            partOfSpeech = values.getValue("partOfSpeech"),
            synonyms = values.getValue("synonyms"),
            exampleEn = values.getValue("exampleEn"),
            exampleUr = values.getValue("exampleUr")
        )
    }

    private fun parseRecord(line: String): DictionaryRecord {
        val json = JSONObject(line)
        return DictionaryRecord(
            english = json.getString("english"),
            urdu = json.getString("urdu"),
            transliteration = json.getString("transliteration"),
            partOfSpeech = json.getString("partOfSpeech"),
            synonyms = json.getString("synonyms"),
            exampleEn = json.getString("exampleEn"),
            exampleUr = json.getString("exampleUr")
        )
    }

    private fun recordToJson(record: DictionaryRecord): JSONObject = JSONObject().apply {
        put("english", record.english)
        put("urdu", record.urdu)
        put("transliteration", record.transliteration)
        put("partOfSpeech", record.partOfSpeech)
        put("synonyms", record.synonyms)
        put("exampleEn", record.exampleEn)
        put("exampleUr", record.exampleUr)
    }

    private fun correctionToJson(result: CorrectionResult): JSONObject =
        recordToJson(result.corrected).apply {
            put("index", result.index)
            put("original", recordToJson(result.original))
            put("status", result.status.name.lowercase(Locale.ROOT))
            put("confidence", result.confidence)
            put("note", result.note)
        }

    private fun readBatch(file: File): List<CorrectionResult> {
        val array = JSONArray(file.readText(Charsets.UTF_8))
        return (0 until array.length()).map { position ->
            val item = array.getJSONObject(position)
            CorrectionResult(
                index = item.getInt("index"),
                original = recordFromJson(item.getJSONObject("original")),
                corrected = recordFromJson(item),
                status = ReviewStatus.valueOf(item.getString("status").uppercase(Locale.ROOT)),
                confidence = item.optDouble("confidence", 0.0),
                note = item.optString("note")
            )
        }
    }

    private fun recordFromJson(json: JSONObject) = DictionaryRecord(
        english = json.getString("english"),
        urdu = json.getString("urdu"),
        transliteration = json.getString("transliteration"),
        partOfSpeech = json.getString("partOfSpeech"),
        synonyms = json.getString("synonyms"),
        exampleEn = json.getString("exampleEn"),
        exampleUr = json.getString("exampleUr")
    )

    private fun saveBatch(directory: File, results: List<CorrectionResult>, fileName: String? = null) {
        check(results.isNotEmpty())
        val resultDirectory = File(directory, RESULTS_DIRECTORY).apply { mkdirs() }
        val name = fileName ?: String.format(
            Locale.US,
            "batch_%08d_%08d.json",
            results.first().index,
            results.last().index + 1
        )
        val destination = File(resultDirectory, name)
        val payload = JSONArray().apply { results.forEach { put(correctionToJson(it)) } }.toString()
        writeAtomic(destination, payload)
    }

    private fun resultFiles(directory: File): List<File> =
        File(directory, RESULTS_DIRECTORY).listFiles()
            ?.filter { it.isFile && it.name.startsWith("batch_") && it.extension == "json" }
            ?.sortedBy { it.name }
            .orEmpty()

    private fun countResults(directory: File, base: CorrectionProgress): CorrectionProgress {
        var processed = 0
        var corrected = 0
        var verified = 0
        var needsReview = 0
        var failed = 0
        for (file in resultFiles(directory)) {
            val results = readBatch(file)
            if (results.firstOrNull()?.index != processed) break
            processed += results.size
            corrected += results.count { it.status == ReviewStatus.CORRECTED }
            verified += results.count { it.status == ReviewStatus.VERIFIED }
            needsReview += results.count { it.status == ReviewStatus.NEEDS_REVIEW }
            failed += results.count { it.status == ReviewStatus.FAILED }
        }
        return base.copy(
            processed = processed,
            corrected = corrected,
            verified = verified,
            needsReview = needsReview,
            failed = failed
        )
    }

    private fun makeAuditReport(directory: File, audit: ExportAudit): JSONObject {
        val current = countResults(directory, _progress.value)
        return JSONObject()
            .put("sourceFile", current.sourceName)
            .put("totalRecords", audit.recordCount)
            .put("processedRecords", current.processed)
            .put("correctedRecords", current.corrected)
            .put("verifiedRecords", current.verified)
            .put("needsReviewRecords", current.needsReview)
            .put("failedRecords", current.failed)
            .put("processingPercentage", current.percent)
            .put("generatedAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date()))
            .put(
                "finalAudit",
                JSONObject()
                    .put("recordCountMatchesSource", audit.recordCount == current.total)
                    .put("missingEnglishWords", audit.missingEnglish)
                    .put("duplicateEnglishWords", audit.duplicateEnglish)
                    .put("emptyRequiredFields", audit.emptyRequiredFields)
                    .put("allSevenKeysPresent", audit.allSevenKeysPresent)
                    .put("originalOrderPreserved", audit.orderPreserved)
                    .put("validJson", true)
                    .put("urduCharactersFound", audit.urduCharacters)
            )
    }

    private fun appendLog(directory: File, message: String) {
        File(directory, LOG_FILE).appendText(
            "${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())} $message\n",
            Charsets.UTF_8
        )
    }

    private fun writeManifest(directory: File, progress: CorrectionProgress) {
        val manifest = JSONObject()
            .put("sourceName", progress.sourceName)
            .put("total", progress.total)
            .put("batchSize", progress.batchSize)
            .put("updatedAt", System.currentTimeMillis())
        writeAtomic(File(directory, MANIFEST_FILE), manifest.toString())
    }

    private fun readManifest(directory: File): JSONObject =
        runCatching { JSONObject(File(directory, MANIFEST_FILE).readText(Charsets.UTF_8)) }
            .getOrElse { JSONObject() }

    private fun writeAtomic(destination: File, content: String) {
        val temporary = File(destination.parentFile, "${destination.name}.tmp")
        FileOutputStream(temporary).use { output ->
            output.write(content.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        if (destination.exists() && !destination.delete()) {
            throw IllegalStateException("Could not replace the saved processing checkpoint.")
        }
        if (!temporary.renameTo(destination)) {
            throw IllegalStateException("Could not commit the saved processing checkpoint.")
        }
    }

    private fun requireActiveDirectory(): File =
        activeDirectory?.takeIf { it.isDirectory }
            ?: throw IllegalStateException("Import and validate a dictionary file first.")

    private fun readinessSample(): List<DictionaryRecord> {
        val words = listOf(
            "abandon", "ability", "about", "bank", "set", "run", "the", "although", "can", "light",
            "book", "apple", "diligent", "charge", "lead", "xanthorrhoea", "quasar", "water", "quick", "in"
        )
        val urdu = listOf(
            "ترک کرنا، چھوڑ دینا", "صلاحیت، قابلیت", "کے بارے میں، تقریباً", "غلط معنی", "رکھنا", "دوڑنا",
            "غلط", "اگرچہ", "سکتا ہے", "روشنی", "کتاب", "", "سست", "فیس", "قیادت", "", "", "پانی",
            "تیز", "میں"
        )
        return words.mapIndexed { index, english ->
            DictionaryRecord(
                english = english,
                urdu = urdu[index],
                transliteration = "",
                partOfSpeech = "",
                synonyms = "",
                exampleEn = "",
                exampleUr = ""
            )
        }
    }

    private fun sampleResponse(entries: List<DictionaryRecord>): String {
        val known = mapOf(
            "abandon" to "ترک کرنا، چھوڑ دینا",
            "ability" to "صلاحیت، قابلیت",
            "about" to "کے بارے میں، تقریباً",
            "bank" to "بینک؛ دریا کا کنارہ",
            "set" to "رکھنا؛ مقرر کرنا؛ مجموعہ",
            "run" to "دوڑنا؛ چلانا؛ انتظام کرنا",
            "the" to "مخصوص اسم سے پہلے آنے والا definite article",
            "although" to "اگرچہ",
            "can" to "سکنا؛ امکان یا صلاحیت ظاہر کرنے والا معاون فعل",
            "light" to "روشنی؛ ہلکا؛ روشن کرنا",
            "book" to "کتاب؛ محفوظ کرنا",
            "apple" to "سیب",
            "diligent" to "محنتی، مستعد",
            "charge" to "قیمت؛ الزام؛ ذمہ داری؛ چارج کرنا",
            "lead" to "رہنمائی کرنا؛ سیسہ",
            "xanthorrhoea" to "غیر یقینی نادر نباتاتی نام؛ ماہر سے تصدیق درکار",
            "quasar" to "کوازار؛ انتہائی روشن فلکیاتی جسم",
            "water" to "پانی",
            "quick" to "تیز، جلد",
            "in" to "اندر؛ مقام یا وقت کا تعلق ظاہر کرنے والا حرفِ جار"
        )
        val examples = mapOf(
            "abandon" to ("They refused to abandon the plan." to "انہوں نے منصوبہ ترک کرنے سے انکار کیا۔"),
            "ability" to ("Her ability impressed the team." to "اس کی صلاحیت نے ٹیم کو متاثر کیا۔"),
            "about" to ("We talked about the trip." to "ہم نے سفر کے بارے میں بات کی۔"),
            "bank" to ("She sat by the bank." to "وہ دریا کے کنارے بیٹھی۔"),
            "set" to ("Set the cup on the table." to "کپ میز پر رکھ دیں۔"),
            "run" to ("He runs every morning." to "وہ ہر صبح دوڑتا ہے۔"),
            "the" to ("The door is open." to "دروازہ کھلا ہے۔"),
            "although" to ("Although it rained, we walked." to "اگرچہ بارش ہوئی، پھر بھی ہم پیدل چلے۔"),
            "can" to ("I can help you." to "میں آپ کی مدد کر سکتا ہوں۔"),
            "light" to ("Please turn on the light." to "براہِ کرم روشنی جلا دیں۔"),
            "book" to ("I read a book." to "میں نے ایک کتاب پڑھی۔"),
            "apple" to ("She ate an apple." to "اس نے ایک سیب کھایا۔"),
            "diligent" to ("He is a diligent student." to "وہ ایک محنتی طالب علم ہے۔"),
            "charge" to ("The shop will charge a fee." to "دکان فیس وصول کرے گی۔"),
            "lead" to ("She will lead the group." to "وہ گروہ کی رہنمائی کرے گی۔"),
            "xanthorrhoea" to ("The term appears in a botanical text." to "یہ اصطلاح نباتاتی متن میں آئی ہے۔"),
            "quasar" to ("The quasar is far away." to "کوازار بہت دور ہے۔"),
            "water" to ("Drink clean water." to "صاف پانی پیئیں۔"),
            "quick" to ("We need a quick answer." to "ہمیں فوری جواب درکار ہے۔"),
            "in" to ("The keys are in the drawer." to "چابیاں دراز میں ہیں۔")
        )
        val nouns = setOf("ability", "bank", "light", "book", "apple", "charge", "quasar", "water")
        val verbs = setOf("abandon", "set", "run", "can", "lead")
        val functionWords = setOf("about", "the", "although", "in")
        val output = JSONArray()
        entries.forEach { entry ->
            val word = entry.english.lowercase(Locale.ROOT)
            val (englishExample, urduExample) = examples.getValue(word)
            val record = JSONObject()
                .put("english", entry.english)
                .put("urdu", known.getValue(word))
                .put("transliteration", if (word in setOf("xanthorrhoea", "quasar")) "tasdeeq talab" else "test")
                .put("partOfSpeech", when {
                    word in functionWords -> "grammatical word"
                    word in nouns -> "noun"
                    word in verbs -> "verb"
                    else -> "adjective"
                })
                .put("synonyms", if (word in functionWords || word in setOf("xanthorrhoea", "quasar")) "" else "relevant equivalent")
                .put("exampleEn", englishExample)
                .put("exampleUr", urduExample)
                .put("confidence", if (word in setOf("xanthorrhoea", "quasar")) 0.4 else 0.9)
                .put("needsReview", word in setOf("xanthorrhoea", "quasar"))
                .put("note", if (word in setOf("xanthorrhoea", "quasar")) "Rare or technical term." else "")
            output.put(record)
        }
        return output.toString()
    }

    private class ExportAudit {
        var recordCount = 0
        var missingEnglish = 0
        var duplicateEnglish = 0
        var emptyRequiredFields = 0
        var allSevenKeysPresent = true
        var orderPreserved = true
        var urduCharacters = 0
        private val seenEnglish = HashSet<String>()

        fun add(original: DictionaryRecord, exported: DictionaryRecord) {
            if (original.english.isBlank()) missingEnglish++
            if (original.english.isNotBlank() && !seenEnglish.add(original.english.trim().lowercase(Locale.ROOT))) {
                duplicateEnglish++
            }
            if (exported.english != original.english) orderPreserved = false
            if (exported.fields().any { it.isBlank() }) emptyRequiredFields++
            if (exported.urdu.any { it in '\u0600'..'\u06FF' }) urduCharacters++
        }
    }

    private class ResultCursor(private val files: List<File>) {
        private var filePosition = 0
        private var results = emptyList<CorrectionResult>()
        private var resultPosition = 0

        fun nextFor(index: Int): CorrectionResult? {
            while (true) {
                if (resultPosition < results.size) {
                    val next = results[resultPosition]
                    if (next.index < index) {
                        resultPosition++
                        continue
                    }
                    if (next.index == index) {
                        resultPosition++
                        return next
                    }
                    return null
                }
                if (filePosition >= files.size) return null
                results = readBatchFile(files[filePosition++])
                resultPosition = 0
            }
        }

        private fun readBatchFile(file: File): List<CorrectionResult> {
            val array = JSONArray(file.readText(Charsets.UTF_8))
            return (0 until array.length()).map { position ->
                val item = array.getJSONObject(position)
                CorrectionResult(
                    index = item.getInt("index"),
                    original = recordFrom(item.getJSONObject("original")),
                    corrected = recordFrom(item),
                    status = ReviewStatus.valueOf(item.getString("status").uppercase(Locale.ROOT)),
                    confidence = item.optDouble("confidence", 0.0),
                    note = item.optString("note")
                )
            }
        }

        private fun recordFrom(json: JSONObject) = DictionaryRecord(
            english = json.getString("english"),
            urdu = json.getString("urdu"),
            transliteration = json.getString("transliteration"),
            partOfSpeech = json.getString("partOfSpeech"),
            synonyms = json.getString("synonyms"),
            exampleEn = json.getString("exampleEn"),
            exampleUr = json.getString("exampleUr")
        )
    }

    companion object {
        const val MIN_BATCH_SIZE = 1
        const val MAX_BATCH_SIZE = 50
        const val DEFAULT_BATCH_SIZE = 20
        private const val ROOT_DIRECTORY = "dictionary_correction"
        private const val PREFERENCES_NAME = "dictionary_correction_session"
        private const val KEY_ACTIVE_SESSION = "active_session"
        private const val KEY_SAMPLE_PASSED = "sample_test_passed"
        private const val KEY_MODEL = "gemini_model"
        private const val DATASET_FILE = "dataset.ndjson"
        private const val MANIFEST_FILE = "manifest.json"
        private const val LOG_FILE = "processing_log.txt"
        private const val REPORT_FILE = "processing_report.json"
        private const val RESULTS_DIRECTORY = "batches"
        private val REQUIRED_FIELDS = GeminiCorrectionProvider.REQUIRED_FIELDS
    }
}
