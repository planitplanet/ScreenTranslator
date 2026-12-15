package com.example.screentranslator

import android.content.Context
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel

/** Downloads of language data (OCR script packs and translation models). */
object Packs {
    private val DEMO_SCRIPTS = listOf("chinese", "japanese")
    private val DEMO_LANGS = listOf("zh", "ja", "en")

    fun downloadModels(tags: List<String>, done: (Boolean) -> Unit) {
        val mgr = RemoteModelManager.getInstance()
        val tasks = tags.map {
            mgr.download(TranslateRemoteModel.Builder(it).build(), DownloadConditions.Builder().build())
        }
        Tasks.whenAllComplete(tasks)
            .addOnSuccessListener { r -> done(r.all { it.isSuccessful }) }
            .addOnFailureListener { done(false) }
    }

    fun installScripts(ctx: Context, packs: List<ScriptPack>, done: (Boolean) -> Unit) {
        val recs = packs.map { it.create() }
        val req = ModuleInstallRequest.newBuilder().apply { recs.forEach { addApi(it) } }.build()
        ModuleInstall.getClient(ctx).installModules(req).addOnCompleteListener { t ->
            recs.forEach { it.close() }
            done(t.isSuccessful)
        }
    }

    /**
     * First run: install Chinese and Japanese so the app visibly works straight away
     * (Chinese / Japanese text -> English). Retries on the next launch if it couldn't finish.
     */
    fun setupDemo(ctx: Context, status: (String) -> Unit) {
        val p = Prefs.sp(ctx)
        if (p.getBoolean(Prefs.FIRST_RUN_DONE, false)) return
        status("Setting up the demo (Chinese and Japanese to English)…")
        installScripts(ctx, Scripts.ALL.filter { it.id in DEMO_SCRIPTS }) { scriptsOk ->
            downloadModels(DEMO_LANGS) { modelsOk ->
                if (scriptsOk && modelsOk) {
                    p.edit().putBoolean(Prefs.FIRST_RUN_DONE, true).putString(Prefs.DOWNLOADED, "en,ja,zh")
                        .putInt(Prefs.SCRIPTS_REV, p.getInt(Prefs.SCRIPTS_REV, 0) + 1).apply()
                    status("✓ Demo ready. Open a Chinese or Japanese page and it will show in English.")
                } else {
                    status("Demo setup didn't finish (needs internet and Google Play services). It retries when you reopen the app.")
                }
            }
        }
    }
}
