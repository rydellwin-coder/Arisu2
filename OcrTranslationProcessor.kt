package com.instant.screentranslator

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.util.LruCache
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class TranslatedBlock(val text: String, val box: Rect, val lines: Int, val background: Int) {
    val textColor: Int get() = if (Color.luminance(background) > 0.18f) Color.BLACK else Color.WHITE
}

data class ScreenTranslation(val blocks: List<TranslatedBlock>, val warning: String? = null)

class OcrTranslationProcessor(private val settings: SettingsRepository) : AutoCloseable {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val translator = newTranslator()
    private val cache = LruCache<String, String>(500)

    suspend fun process(bitmap: Bitmap): ScreenTranslation = withContext(Dispatchers.Default) {
        val ocr = recognizer.process(InputImage.fromBitmap(bitmap, 0)).await()
        val found = ocr.textBlocks.mapNotNull { block ->
            val box = block.boundingBox ?: return@mapNotNull null
            val source = block.text.replace('\n', ' ').trim()
            if (source.count(Char::isLetter) < 2 || VIETNAMESE.containsMatchIn(source)) null
            else TranslatedBlock(source, box, block.lines.size.coerceAtLeast(1), backgroundColor(bitmap, box))
        }
        if (found.isEmpty()) return@withContext ScreenTranslation(found)

        val sources = found.map { it.text }
        var warning: String? = null
        val translated = if (settings.useGemini && settings.apiKey.isNotBlank()) {
            try {
                gemini(sources)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                warning = "Gemini lỗi (${e.message}), đã dùng bản offline"
                offline(sources)
            }
        } else {
            offline(sources)
        }
        ScreenTranslation(found.zip(translated) { block, vi -> block.copy(text = vi) }, warning)
    }

    /** Màu phổ biến nhất ngay ngoài mép trên/dưới của khung chữ. */
    private fun backgroundColor(bitmap: Bitmap, box: Rect): Int {
        val samples = (0..10).flatMap { i ->
            val x = (box.left + box.width() * i / 10).coerceIn(0, bitmap.width - 1)
            listOf(box.top - 4, box.bottom + 4).map { y ->
                bitmap.getPixel(x, y.coerceIn(0, bitmap.height - 1))
            }
        }
        return samples.groupBy { it and 0xF0F0F0 }.values.maxBy { it.size }.first()
    }

    private suspend fun offline(sources: List<String>): List<String> = coroutineScope {
        translator.downloadModelIfNeeded().await()
        sources.map { source ->
            async {
                cache.get(source)
                    ?: translator.translate(source).await().also { cache.put(source, it) }
            }
        }.awaitAll()
    }

    private suspend fun gemini(sources: List<String>): List<String> = withContext(Dispatchers.IO) {
        val prompt = "Translate each English string in this JSON array into natural, concise Vietnamese. " +
            "Keep names, numbers and code unchanged. Return only a JSON array of strings " +
            "with the same length and order.\n" + JSONArray(sources)
        val part = JSONObject().put("text", prompt)
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(part))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${settings.model}:generateContent"
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8_000
            connection.readTimeout = 20_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("x-goog-api-key", settings.apiKey)
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
            val response = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val parts = response.getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
            val text = (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }
            val array = JSONArray(text.trim())
            check(array.length() == sources.size) { "số đoạn trả về không khớp" }
            List(array.length()) { array.getString(it) }
        } finally {
            connection.disconnect()
        }
    }

    override fun close() {
        recognizer.close()
        translator.close()
    }

    companion object {
        // Bỏ qua chữ đã là tiếng Việt.
        private val VIETNAMESE =
            Regex("[ăđơưạảấầậắằẹẻếềệểịỉọỏốồộổớờợởụủứừựửỳỵỷỹ]", RegexOption.IGNORE_CASE)

        private fun newTranslator() = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.VIETNAMESE)
                .build()
        )

        suspend fun downloadModel() {
            newTranslator().use { it.downloadModelIfNeeded().await() }
        }
    }
}
