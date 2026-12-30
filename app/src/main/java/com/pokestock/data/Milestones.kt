package com.pokestock.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Spots when a card you just added finishes a binder page or a whole binder. Each one is celebrated once. */
object Milestones {
    data class Party(val title: String, val sub: String, val big: Boolean, val at: Long = System.currentTimeMillis())
    var party by mutableStateOf<Party?>(null)

    fun gained(ctx: Context, cards: List<String>, slots: List<Int>) {
        val seen = ctx.getSharedPreferences("milestones", Context.MODE_PRIVATE)
        val found = ArrayList<Party>()
        fun once(id: String, p: Party) { if (!seen.getBoolean(id, false)) { seen.edit().putBoolean(id, true).apply(); found.add(p) } }
        val cat = AppState.catalog

        val bySet = HashMap<String, HashSet<String>>()
        for (k in cards) {
            val c = cat.byKey[k.substringBefore('|')] ?: continue
            for (b in Binder.bindersFor(c.set.key)) bySet.getOrPut(b) { HashSet() }.add(k)
        }
        for ((key, keys) in bySet) {
            val set = cat.setByKey[key] ?: continue
            val mode = Binder.modeOf(set); if (mode.isEmpty()) continue
            val pockets = Binder.pockets(set, mode)
            val hit = pockets.indices.filter { pockets[it].card.key + "|" + pockets[it].variant in keys }
            if (hit.isEmpty()) continue
            if (pockets.all { it.owned }) once("$key|$mode|all", Party("${set.name} complete!", "${Binder.modeName(mode)} · all ${pockets.size} pockets filled", true))
            else hit.map { it / 9 }.distinct().forEach { pg ->
                if (pockets.subList(pg * 9, minOf(pockets.size, pg * 9 + 9)).all { it.owned }) once("$key|$mode|$pg", Party("Page ${pg + 1} complete", set.name, false))
            }
        }
        for (dex in slots) {
            fun full(range: IntRange) = range.all { AppState.store.binderCard(it) != null }
            val pg = (dex - 1) / 16
            if (full(1..Species.count)) once("dex|all", Party("Pokédex complete!", "All ${Species.count} slots filled", true))
            else if (full(pg * 16 + 1..minOf(Species.count, pg * 16 + 16))) once("dex|$pg", Party("Page ${pg + 1} complete", "Pokédex binder", false))
        }
        (found.firstOrNull { it.big } ?: found.lastOrNull())?.let { party = it }
    }
}
