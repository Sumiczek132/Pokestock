package com.pokestock.data

/** A line of text read inside the card frame. Positions run 0..1 from the frame's top left corner. */
data class ReadLine(val text: String, val cx: Float, val cy: Float)

/** How sure one camera picture is about a card. */
enum class Sure { NAME, CODE, NUMBER }

/**
 * What one picture says. [cards] holds the possible cards, best first. More than one means they can't be told
 * apart, so the person has to pick.
 */
data class Reading(val cards: List<Card>, val sure: Sure) {
    val key get() = cards.joinToString("|") { it.key }
}

/**
 * Works out which card is in the frame from the number printed at the bottom, backed up by the name at the top
 * and the set code. A number on its own is never trusted, because one misread digit is a different card.
 */
object ScanMatch {
    private val numRe = Regex("([A-Z]*)(?<!\\d)0*(\\d{1,4}) ?/ ?([A-Z]{0,3})0*(\\d{1,3})(?!\\d)")
    private val promoRe = Regex("(?<![A-Z0-9])([A-Z]{2,4}) ?(?:EN)? ?0*(\\d{1,3})(?![\\d/])")
    private val tokenRe = Regex("[A-Z0-9]{2,5}")
    private val localRe = Regex("^([A-Z]*)0*(\\d+)$")
    private val suffix = Regex("\\b(ex|gx|v|vmax|vstar|break|mega|m|lv|x|prime|legend)\\b")

    private val GALLERY = setOf("TG", "GG", "RC")

    private const val BOTTOM = 0.72f
    private const val TOP = 0.24f

    /** Sets that reprint old cards with their old number, so a scan can't tell the reprint from the original. */
    private val REPRINTS = listOf("EN:30th-c" to "2023-07-01", "EN:cel25cc" to "2017-07-01")

    fun letters(s: String) = s.lowercase().replace(suffix, " ").map { if (it in 'a'..'z') it else foldAccent(it) }.filter { it in 'a'..'z' }.joinToString("")
    private fun foldAccent(c: Char) = when (c) { 'é', 'è', 'ê' -> 'e'; 'á', 'à' -> 'a'; 'ñ' -> 'n'; '0' -> 'o'; '1' -> 'l'; '5' -> 's'; else -> ' ' }

    /** True when [name] appears in [text], allowing about one misread letter in six. */
    fun nameIn(name: String, text: String): Boolean {
        val n = letters(name)
        if (n.length < 2 || text.isEmpty()) return false
        if (text.contains(n)) return true
        val allowed = n.length / 6
        if (allowed == 0) return false
        // Best match of the name anywhere in the text (edit distance with a free start and end).
        var prev = IntArray(text.length + 1)
        for (i in 1..n.length) {
            val cur = IntArray(text.length + 1); cur[0] = i
            for (j in 1..text.length) cur[j] = minOf(prev[j - 1] + if (n[i - 1] == text[j - 1]) 0 else 1, prev[j] + 1, cur[j - 1] + 1)
            prev = cur
        }
        return prev.min() <= allowed
    }

    private class Hit(val card: Card, val name: Boolean, val code: Boolean, val total: Boolean)

    fun read(lines: List<ReadLine>, cat: Catalog): Reading? {
        val bottom = lines.filter { it.cy >= BOTTOM }.joinToString("\n") { it.text.uppercase() }
        if (bottom.isEmpty()) return null
        val top = letters(lines.filter { it.cy <= TOP }.joinToString(" ") { it.text })
        val tokens = tokenRe.findAll(bottom).map { it.value }.toHashSet()
        val hits = LinkedHashMap<String, Hit>()

        fun consider(s: CardSet, prefix: String, n: Int, code: Boolean, total: Boolean) {
            for (c in s.cards) {
                val lm = localRe.find(c.localId.uppercase()) ?: continue
                if (lm.groupValues[1] != prefix || lm.groupValues[2].toInt() != n) continue
                hits[c.key] = Hit(c, s.lang == "EN" && nameIn(c.name, top), code, total)
            }
        }

        for (m in numRe.findAll(bottom)) {
            // Gallery cards print their letters on both sides (TG05/TG30). Letters only in front are the language
            // or set code ("MEG EN 103/132"), not part of the number.
            val prefix = m.groupValues[3].ifEmpty { m.groupValues[1].takeIf { it in GALLERY } ?: "" }
            val n = m.groupValues[2].toInt(); val total = m.groupValues[4].toInt()
            for (s in cat.sets) {
                if (s.custom || (s.lang != "EN" && s.lang != "JA" && s.lang != "ZH")) continue
                if (s.lang == "ZH") {
                    // The name can't be read in Chinese, so it needs the set code too. Gem Packs print /07, which isn't the set's size.
                    if (codeIn(s, tokens) && (s.total == total || s.total == 0)) consider(s, prefix, n, true, true)
                    continue
                }
                if (s.total != total) continue
                consider(s, prefix, n, codeIn(s, tokens), true)
            }
        }
        // Promos have no total: "MEP EN 096", "SWSH123".
        if (hits.isEmpty()) for (m in promoRe.findAll(bottom)) {
            val code = m.groupValues[1]; val n = m.groupValues[2].toInt()
            for (s in cat.sets) {
                if (s.custom || s.lang != "EN") continue
                if (s.abbr.equals(code, true) && (s.total == 0 || s.id == "mep" || s.id == "svp")) consider(s, "", n, true, false)
                else if (s.name.contains("Promo")) consider(s, code, n, true, false)
            }
        }
        if (hits.isEmpty()) return null

        val all = hits.values.toList()
        val named = all.filter { it.name }
        val coded = all.filter { it.code && it.total }
        // The name decides; the set code separates two sets with the same count.
        val best = named.filter { it.code }.ifEmpty { named }.ifEmpty { coded }.ifEmpty { all }
        val sure = if (named.isNotEmpty()) Sure.NAME else if (coded.isNotEmpty()) Sure.CODE else Sure.NUMBER
        val cards = best.map { it.card }.sortedWith(compareByDescending<Card> { it.set.lang == "EN" }.thenByDescending { it.set.date }).toMutableList()
        if (sure == Sure.NAME && cards.size == 1) cards.addAll(reprintsOf(cards[0], cat))
        return Reading(cards.take(6), sure)
    }

    private fun codeIn(s: CardSet, tokens: Set<String>): Boolean {
        // Japanese cards print the set id itself (SV4a, M6a).
        val code = if (s.lang == "JA") s.id else s.abbr
        return code.length >= 2 && code.uppercase() in tokens
    }

    private fun reprintsOf(c: Card, cat: Catalog): List<Card> {
        val out = ArrayList<Card>()
        for ((key, before) in REPRINTS) {
            if (c.set.key == key || c.set.lang != "EN" || c.set.date.isEmpty() || c.set.date >= before) continue
            cat.setByKey[key]?.cards?.filterTo(out) { letters(it.name) == letters(c.name) && it.name.length == c.name.length }
        }
        return out
    }
}

/**
 * Decides when to accept the card in the frame. The same card has to be read steadily for a moment: about 0.7s when
 * the name backs up the number, twice that when only the set code does. A number alone, or two cards that can't be
 * told apart, is never accepted: the screen offers them to tap. After a card is accepted, the frame has to be empty
 * (or show a different card) before anything else counts.
 */
class ScanTracker {
    enum class State { EMPTY, READING, UNSURE, DONE }
    var state = State.EMPTY; private set
    /** 0..1 while holding steady. */
    var progress = 0f; private set
    var reading: Reading? = null; private set

    private var firstSeen = 0L
    private var lastSeen = 0L
    private var frames = 0
    private var firm = 0                    // pictures that agreed at the current level of certainty
    private var accepted: Reading? = null
    private var odd = 0

    private fun clear() { state = State.EMPTY; progress = 0f; reading = null; frames = 0; firm = 0; odd = 0 }
    fun reset() { clear(); accepted = null }

    /** The person picked one of the offered cards, or added it by hand: wait for the next card. */
    fun settle() { accepted = reading; state = State.DONE; progress = 1f; odd = 0 }

    /** Two pictures of the same card, even if one of them missed the name and is less sure. */
    private fun same(a: Reading, b: Reading): Boolean {
        if (a.key == b.key) return true
        val (surer, other) = if (a.sure <= b.sure) a to b else b to a
        return surer.sure != other.sure && surer.cards[0].key in other.cards.map { it.key }
    }

    /** Feed one picture's reading (null = no card number seen). Returns the card once it's accepted. */
    fun feed(r: Reading?, now: Long): Card? {
        if (r == null) {
            if (now - lastSeen > GONE_MS) reset()
            return null
        }
        val done = accepted
        if (done != null && same(done, r)) { lastSeen = now; odd = 0; frames = 0; state = State.DONE; progress = 1f; reading = done; return null }
        val cur0 = reading.takeIf { frames > 0 }
        if (cur0 != null && !same(cur0, r)) {
            // A single odd reading shouldn't throw away a card that's being held steady.
            if (odd < 1) { odd++; lastSeen = now; return null }
            frames = 0
        }
        odd = 0; lastSeen = now
        if (frames == 0) { firstSeen = now; firm = 0; reading = r }
        frames++
        // Keep the surest reading, so a picture that misses the name doesn't slow it down.
        if (r.sure < reading!!.sure) { reading = r; firm = 1 } else if (r.sure == reading!!.sure) firm++
        val cur = reading!!
        val held = now - firstSeen
        if (cur.sure == Sure.NUMBER || cur.cards.size > 1) {
            progress = 0f
            state = if (firm >= 3 && held >= UNSURE_MS) State.UNSURE else State.READING
            return null
        }
        val need = if (cur.sure == Sure.NAME) NAME_MS else CODE_MS
        progress = minOf(1f, held.toFloat() / need)
        state = State.READING
        if (frames < 3 || firm < 2 || held < need) return null
        accepted = cur; state = State.DONE; progress = 1f; frames = 0
        return cur.cards[0]
    }

    companion object {
        const val NAME_MS = 700L
        const val CODE_MS = 1400L
        const val UNSURE_MS = 900L
        const val GONE_MS = 700L
    }
}
