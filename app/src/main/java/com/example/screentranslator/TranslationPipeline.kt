package com.example.screentranslator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await
import kotlin.math.min

/** One translated piece of text, in capture-bitmap coordinates. */
data class TBlock(val rect: Rect, val text: String, val bg: Int, val fg: Int)

/** An OCR script pack. Its model is downloaded by Google Play services, not shipped in the APK. */
class ScriptPack(val id: String, val label: String, val create: () -> TextRecognizer)

object Scripts {
    /** Which OCR script reads a given source language. */
    fun idFor(lang: String) = when (lang) {
        "ja" -> "japanese"
        "zh" -> "chinese"
        "ko" -> "korean"
        "hi", "mr", "ne" -> "devanagari"
        else -> "latin"
    }

    val ALL = listOf(
        ScriptPack("latin", "Latin (English, Spanish, French, German, …)") { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) },
        ScriptPack("chinese", "Chinese") { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) },
        ScriptPack("japanese", "Japanese") { TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()) },
        ScriptPack("korean", "Korean") { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) },
        ScriptPack("devanagari", "Devanagari (Hindi, Marathi, Nepali, …)") { TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build()) },
    )
}

/**
 * Bitmap -> OCR (Latin/Chinese/Japanese/Korean/Devanagari) -> language ID -> offline translation.
 * Everything runs on-device through ML Kit.
 */
class TranslationPipeline(
    @Volatile var target: String,
    private val onStatus: (String) -> Unit,
) {
    /** Source languages to translate (the active packs). Text in any other language is left alone. */
    @Volatile var active: Set<String> = emptySet()
    @Volatile private var recognizers: List<TextRecognizer> = emptyList()
    private var warnedNoScripts = false
    private val langId = LanguageIdentification.getClient(
        LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.35f).build()
    )
    private val translators = HashMap<String, Translator>()
    private val ready = HashSet<String>()

    /** Loads recognisers for the script packs that are installed. Returns how many are ready. */
    suspend fun refreshScripts(ctx: Context): Int {
        val client = ModuleInstall.getClient(ctx)
        val ready = ArrayList<TextRecognizer>()
        val needed = active.map { Scripts.idFor(it) }.toSet()
        for (pack in Scripts.ALL.filter { it.id in needed }) { // only the scripts the active packs use
            val rec = pack.create()
            val ok = try {
                client.areModulesAvailable(rec).await().areModulesAvailable()
            } catch (e: Exception) {
                false
            }
            if (ok) ready += rec else rec.close()
        }
        val old = recognizers
        recognizers = ready
        old.forEach { it.close() }
        warnedNoScripts = false
        return ready.size
    }

    private class Cand(val rect: Rect, val text: String, val src: String)

    suspend fun process(bmp: Bitmap, topInset: Int = 0, bottomInset: Int = 0, minWidth: Int = 0): List<TBlock> {
        val input = InputImage.fromBitmap(bmp, 0)
        if (active.isEmpty()) {
            if (!warnedNoScripts) {
                warnedNoScripts = true
                onStatus("No active language pack. Pick one in Language packs.")
            }
            return emptyList()
        }
        if (recognizers.isEmpty()) {
            if (!warnedNoScripts) {
                warnedNoScripts = true
                onStatus("No text packs installed. Open the app → Language packs.")
            }
            return emptyList()
        }

        // 1. OCR with every script recogniser.
        val found = ArrayList<Pair<Rect, String>>()
        for (rec in recognizers) {
            val result = try { rec.process(input).await() } catch (e: Exception) { continue }
            for (b in result.textBlocks) {
                val r = b.boundingBox ?: continue
                val s = b.text.replace('\n', ' ').trim()
                if (s.length < 2 || r.height() < 10) continue
                // System bars and tiny slivers at the edges aren't page content.
                if (r.width() < minWidth) continue
                if (r.centerY() < topInset || r.centerY() > bmp.height - bottomInset) continue
                found += r to s
            }
        }

        // 2. Detect each block's language; drop garbage, text already in the target language.
        val cands = ArrayList<Cand>()
        for ((r, s) in found) {
            val code = try { langId.identifyLanguage(s).await() } catch (e: Exception) { "und" }
            if (code == "und") continue
            val src = TranslateLanguage.fromLanguageTag(code) ?: continue
            if (src == target || src !in active) continue // only the active packs
            cands += Cand(r, s, src)
        }

        // 3. Several recognisers can read the same region: keep the longest reading.
        val kept = ArrayList<Cand>()
        for (c in cands.sortedByDescending { it.text.length }) {
            if (kept.none { overlaps(it.rect, c.rect) }) kept += c
        }

        // 4. Translate.
        val out = ArrayList<TBlock>()
        for (c in kept.take(80)) {
            val t = translate(c.src, c.text) ?: continue
            val bg = sampleBackground(bmp, c.rect)
            val lum = (0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg)) / 255
            out += TBlock(c.rect, t, bg, if (lum > 0.5) Color.BLACK else Color.WHITE)
        }
        return out
    }

    private suspend fun translate(src: String, text: String): String? {
        val key = "$src>$target"
        val tr = translators.getOrPut(key) {
            Translation.getClient(
                TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(target).build()
            )
        }
        return try {
            if (key !in ready) {
                onStatus("Preparing $src → $target model…")
                tr.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
                ready += key
            }
            tr.translate(text).await()
        } catch (e: Exception) {
            onStatus("Model $src → $target isn't available. Connect once to download it.")
            null
        }
    }

    private fun overlaps(a: Rect, b: Rect): Boolean {
        val i = Rect(a)
        if (!i.intersect(b)) return false
        val inter = i.width().toLong() * i.height()
        val smaller = min(a.width().toLong() * a.height(), b.width().toLong() * b.height())
        return inter > smaller / 2
    }

    /** Average the pixels just outside the box: that is the background the text sits on. */
    private fun sampleBackground(bmp: Bitmap, r: Rect): Int {
        val xs = intArrayOf(r.left - 2, r.centerX(), r.right + 2)
        val ys = intArrayOf(r.top - 2, r.centerY(), r.bottom + 2)
        var rr = 0; var gg = 0; var bb = 0; var n = 0
        for (x in xs) for (y in ys) {
            if (x == r.centerX() && y == r.centerY()) continue
            val c = bmp.getPixel(x.coerceIn(0, bmp.width - 1), y.coerceIn(0, bmp.height - 1))
            rr += Color.red(c); gg += Color.green(c); bb += Color.blue(c); n++
        }
        return Color.rgb(rr / n, gg / n, bb / n)
    }

    fun close() {
        recognizers.forEach { it.close() }
        langId.close()
        translators.values.forEach { it.close() }
    }
}
