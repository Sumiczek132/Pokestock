package com.pokestock.data

/** One pocket in a physical binder: a card version, and whether you have it. */
data class Pocket(val card: Card, val variant: String, val owned: Boolean)

object Binder {
    private val MODES = listOf("base" to "Base set", "base_rh" to "Base + reverse", "master" to "Master set")
    private const val STAMP_30 = "+30th-anniversary"

    /**
     * Sets that are collected as one binder. "master" adds [master] after the main set; "grand" also adds [promos]
     * and the special versions of the set's own cards (cosmos holos, battle deck reverses).
     */
    private class Linked(val master: List<Pair<String, IntRange>>, val promos: List<Pair<String, IntRange>>)
    private val LINKED = mapOf(
        "EN:30th" to Linked(
            master = listOf("EN:30th-c" to 1..30, "EN:mee" to 9..16),
            promos = listOf("EN:mep" to 94..110),
        ),
    )

    fun modeName(m: String) = if (m == "grand") "Master + promos" else MODES.firstOrNull { it.first == m }?.second ?: "Base set"

    /** The binder styles that make sense for a set: no "Base + reverse" when the set has no reverse holos. */
    fun modes(set: CardSet): List<Pair<String, String>> {
        val l = MODES.filter { it.first != "base_rh" || hasReverse(set) }
        return if (set.key in LINKED) l + ("grand" to "Master + promos") else l
    }

    fun hasReverse(set: CardSet) = set.cards.any { c -> c.variants.any { it.key == "reverse" } }

    /** The mode to use for a set, allowing for one saved before the set's list changed. */
    fun modeOf(set: CardSet): String {
        val m = AppState.store.binderMode(set.key)
        return if (m.isEmpty() || modes(set).any { it.first == m }) m else "base"
    }

    /** What a mode covers, in a sentence. */
    fun describe(set: CardSet, mode: String): String {
        val end = set.total.takeIf { it > 0 } ?: "end"
        if (set.key == "EN:30th") when (mode) {
            "master" -> return "All 128 cards, the secret rares, the 30 Classic Collection cards and the 8 holo energies, in that order."
            "grand" -> return "The master set, then the promos (MEP 094–110), the cosmos Eevee and the battle deck reverses."
        }
        return when (mode) {
            "master" -> "Every card and every version, secret rares included."
            "base_rh" -> "Cards 1–$end: the normal card plus its reverse holo where there is one."
            else -> "Cards 1–$end, one pocket each. Secret rares and reverses aren't included."
        }
    }

    /** Part of the main numbered set (e.g. 1–182 of 182), not a secret rare. Sets without a count are all "base". */
    fun isBase(c: Card): Boolean {
        val total = c.set.total
        if (total <= 0) return true
        val n = c.localId.toIntOrNull() ?: return false
        return n in 1..total
    }

    /** The version a base-set binder holds: the normal (or holo) card, not reverses or stamped versions. */
    fun mainVariant(c: Card): String =
        c.variants.firstOrNull { it.key.endsWith(STAMP_30) && !it.key.startsWith("reverse") }?.key
            ?: c.variants.firstOrNull { !it.key.startsWith("reverse") && !it.key.contains('+') && !it.key.contains('~') }?.key
            ?: c.variants.first().key

    private fun has(c: Card, v: String) = AppState.store.qty(c.key, v) + AppState.store.slabsOf(c.key, v).size > 0

    fun pockets(set: CardSet, mode: String): List<Pocket> = slots(set, mode, AppState.catalog).map { (c, v) -> Pocket(c, v, has(c, v)) }

    /** The card versions a binder has pockets for, in binder order. */
    fun slots(set: CardSet, mode: String, cat: Catalog): List<Pair<Card, String>> {
        val out = ArrayList<Pair<Card, String>>()
        val link = LINKED[set.key]
        if (link != null && (mode == "master" || mode == "grand")) {
            set.cards.forEach { out.add(it to mainVariant(it)) }
            fun addRange(key: String, range: IntRange, all: Boolean) {
                for (c in cat.setByKey[key]?.cards ?: return) {
                    if ((c.localId.toIntOrNull() ?: continue) !in range) continue
                    if (all) c.variants.filter { !it.key.contains('~') }.forEach { out.add(c to it.key) } else out.add(c to mainVariant(c))
                }
            }
            link.master.forEach { (k, r) -> addRange(k, r, false) }
            if (mode == "grand") {
                link.promos.forEach { (k, r) -> addRange(k, r, true) }
                set.cards.forEach { c -> c.variants.forEach { if (it.key != mainVariant(c) && !it.key.contains('~')) out.add(c to it.key) } }
            }
            return out
        }
        for (c in set.cards) {
            when (mode) {
                "master" -> AppState.versionsOf(c).forEach { v -> if (!v.contains('~')) out.add(c to v) }   // jumbos don't fit a pocket
                "base_rh" -> if (isBase(c)) {
                    out.add(c to mainVariant(c))
                    if (c.variants.any { it.key == "reverse" }) out.add(c to "reverse")
                }
                else -> if (isBase(c)) out.add(c to mainVariant(c))
            }
        }
        return out
    }

    /** Tracked set binders that could hold cards from [setKey]: its own, and any binder it's combined into. */
    fun bindersFor(setKey: String): List<String> =
        listOf(setKey) + LINKED.filter { (_, l) -> (l.master + l.promos).any { it.first == setKey } }.keys

    /** Number shown under a pocket: cards from another set in the same binder say which one. */
    fun pocketNumber(set: CardSet, c: Card): String = when {
        c.set.key == set.key -> c.localId
        c.set.key == "EN:30th-c" -> "CC ${c.localId}"
        c.set.abbr.isNotEmpty() -> "${c.set.abbr} ${c.localId}"
        else -> c.localId
    }

    /**
     * When the card database corrects a card's finish, copies saved under the old one would show up as an extra
     * version that doesn't exist and has no price (30th Celebration was first listed as "normal", then as all-holo).
     * Returns the version such a copy really is, or null to leave it alone.
     */
    fun correctedVariant(c: Card, saved: String): String? {
        if (c.custom || c.variants.any { it.key == saved }) return null
        val base = saved.substringBefore('+'); val stamp = saved.substringAfter('+', "")
        val is30 = c.variants.any { it.key.endsWith(STAMP_30) }
        if (is30) {
            if (stamp.isNotEmpty() && "+$stamp" != STAMP_30) return null
            if (base == "reverse") c.variants.firstOrNull { it.key.startsWith("reverse") }?.let { return it.key }
            return if (base == "normal" || base == "holo" || base == "reverse") mainVariant(c) else null
        }
        // Elsewhere only when there's no doubt: the card exists in a single version, with the same stamp (if any).
        val only = c.variants.singleOrNull()?.key ?: return null
        if ((base == "normal" || base == "holo") && only.substringBefore('+') in setOf("normal", "holo") && only.substringAfter('+', "") == stamp) return only
        return null
    }
}
