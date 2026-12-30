package com.pokestock.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/** Downloads every picture of a set (or binder) so they're there without signal. Carries on while you use the app. */
object PictureSaver {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    /** What's being saved, or null. */
    var key by mutableStateOf<String?>(null); private set
    var done by mutableIntStateOf(0); private set
    var total by mutableIntStateOf(0); private set

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("pictures", Context.MODE_PRIVATE)
    private fun urls(cards: List<Card>) = cards.distinctBy { it.key }.flatMap { listOfNotNull(it.imageUrl(false), it.imageUrl(true)) }.distinct()

    /** True when this list was saved and has no newer pictures since. */
    fun saved(ctx: Context, key: String, cards: List<Card>): Boolean = urls(cards).size.let { it > 0 && prefs(ctx).getInt(key, 0) == it }

    fun start(ctx: Context, key: String, cards: List<Card>, onDone: (String) -> Unit) {
        if (this.key != null) { onDone("Still saving the last one. Tap again when it's finished."); return }
        if (!AppState.isOnline(ctx)) { onDone("Needs signal to download the pictures"); return }
        val app = ctx.applicationContext
        val list = urls(cards)
        if (list.isEmpty()) { onDone("No pictures to save for these cards"); return }
        this.key = key; done = 0; total = list.size
        job = scope.launch {
            var failed = 0; var next = 0
            try {
                List(4) {
                    launch {
                        while (next < list.size) {
                            val url = list[next++]
                            // Shown tiny: only the downloaded file matters, which Coil keeps on disk at full size.
                            val r = app.imageLoader.execute(ImageRequest.Builder(app).data(url).size(16).memoryCachePolicy(CachePolicy.DISABLED).build())
                            if (r is ErrorResult) failed++
                            done++
                        }
                    }
                }.joinAll()
                if (failed == 0) prefs(app).edit().putInt(key, list.size).apply()
                onDone(if (failed == 0) "Pictures saved. They'll show without signal." else "$failed of ${list.size} pictures didn't download. Tap again to get the rest.")
            } finally { this@PictureSaver.key = null }
        }
    }

    fun stop() { job?.cancel() }
}
