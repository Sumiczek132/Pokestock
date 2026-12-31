package com.pokestock.data

import android.util.JsonReader
import java.io.File
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/** Today's Cardmarket prices in pence, keyed by Cardmarket product id. */
class Prices(val date: String, private val map: HashMap<Int, IntArray>) {

    /** Market price for one version of a card, in pence, or null if Cardmarket has none. */
    fun market(card: Card, variantKey: String): Int? {
        val v = card.variants.firstOrNull { it.key == variantKey } ?: return null
        if (v.cm == 0) return null
        val p = map[v.cm] ?: return null
        val isReverse = variantKey.startsWith("reverse")
        // Reverse holos that share a product with the normal card are priced in Cardmarket's "holo" column.
        val shared = card.variants.any { it.cm == v.cm && !it.key.startsWith("reverse") }
        val trend = p[0]; val trendHolo = p[3]; val avg30 = p[1]; val avg30Holo = p[4]
        val value = if (isReverse && shared) firstPositive(trendHolo, avg30Holo)
        else if (isReverse) firstPositive(trendHolo, trend, avg30Holo, avg30)
        else firstPositive(trend, avg30)
        return value
    }

    /** 30-day average and lowest listing for the detail view. */
    fun extra(card: Card, variantKey: String): Pair<Int?, Int?> {
        val v = card.variants.firstOrNull { it.key == variantKey } ?: return null to null
        val p = map[v.cm] ?: return null to null
        val holo = variantKey.startsWith("reverse") && card.variants.any { it.cm == v.cm && !it.key.startsWith("reverse") }
        val a = if (holo) p[4] else p[1]
        val l = if (holo) p[5] else p[2]
        return (a.takeIf { it > 0 }) to (l.takeIf { it > 0 })
    }

    private fun firstPositive(vararg xs: Int): Int? = xs.firstOrNull { it > 0 }

    /**
     * Cardmarket's own rolling averages for one version, oldest first: 30-day, 7-day, 1-day and today's trend.
     * Used to draw a short trend before the app has collected its own daily history.
     */
    fun averages(card: Card, variantKey: String): List<Pair<Int, Int>> {
        val v = card.variants.firstOrNull { it.key == variantKey } ?: return emptyList()
        val p = map[v.cm] ?: return emptyList()
        val rev = variantKey.startsWith("reverse")
        val shared = card.variants.any { it.cm == v.cm && !it.key.startsWith("reverse") }
        val holo = rev && (shared || p[3] > 0)
        val pts = if (holo) listOf(30 to p[4], 7 to p[8], 1 to p[9], 0 to p[3]) else listOf(30 to p[1], 7 to p[6], 1 to p[7], 0 to p[0])
        return pts.filter { it.second > 0 }
    }

    companion object {
        fun empty() = Prices("", HashMap())

        fun load(file: File): Prices {
            val map = HashMap<Int, IntArray>(40000)
            var date = ""
            GZIPInputStream(file.inputStream().buffered(1 shl 16)).use { gz ->
                val r = JsonReader(InputStreamReader(gz, Charsets.UTF_8))
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "date" -> date = r.nextString()
                        "prices" -> {
                            r.beginObject()
                            while (r.hasNext()) {
                                val id = r.nextName().toIntOrNull()
                                if (id == null) { r.skipValue(); continue }
                                val a = IntArray(10)
                                r.beginArray()
                                var i = 0
                                while (r.hasNext()) { val x = r.nextString().toDoubleOrNull()?.toInt() ?: 0; if (i < 10) a[i] = x; i++ }
                                r.endArray()
                                map[id] = a
                            }
                            r.endObject()
                        }
                        else -> r.skipValue()
                    }
                }
                r.endObject()
            }
            return Prices(date, map)
        }
    }
}

/**
 * Price history: up to 35 daily and 52 weekly points per product. Kept packed and only unpacked for the card you
 * look at, so it opens in a moment and takes little memory. Written by scripts/build-prices.mjs ("PH02").
 */
class History(val days: List<String>, val weeks: List<String>, private val ids: IntArray, private val offs: IntArray, private val body: ByteArray) {

    /** daily, daily holo, weekly, weekly holo; null if the product has no history. */
    private fun unpack(cm: Int): Array<IntArray>? {
        val at = java.util.Arrays.binarySearch(ids, cm)
        if (at < 0) return null
        var pos = offs[at]
        fun varint(): Int { var x = 0; var sh = 0; while (true) { val b = body[pos++].toInt(); x = x or ((b and 127) shl sh); if (b >= 0) return x; sh += 7 } }
        return Array(4) {
            var last = 0
            IntArray(varint()) { val z = varint(); last += if (z and 1 == 0) z ushr 1 else -((z ushr 1) + 1); last }
        }
    }

    /** Points (date, pence) for one version, oldest first, weekly then daily. */
    fun series(card: Card, variantKey: String): List<Pair<String, Int>> {
        val v = card.variants.firstOrNull { it.key == variantKey } ?: return emptyList()
        if (v.cm == 0) return emptyList()
        val s = unpack(v.cm) ?: return emptyList()
        val shared = card.variants.any { it.cm == v.cm && !it.key.startsWith("reverse") }
        val rev = variantKey.startsWith("reverse")
        val hasHolo = s[1].any { it > 0 } || s[3].any { it > 0 }
        val col = if (rev && (shared || hasHolo)) 1 else 0
        val out = ArrayList<Pair<String, Int>>()
        val firstDay = days.firstOrNull() ?: "9999"
        val w = s[2 + col]; val d = s[col]
        for (i in weeks.indices) if (weeks[i] < firstDay && i < w.size && w[i] > 0) out.add(weeks[i] to w[i])
        for (i in days.indices) if (i < d.size && d[i] > 0) out.add(days[i] to d[i])
        return out
    }

    companion object {
        fun empty() = History(emptyList(), emptyList(), IntArray(0), IntArray(0), ByteArray(0))

        fun load(file: File): History {
            val all = java.nio.ByteBuffer.wrap(GZIPInputStream(file.inputStream().buffered(1 shl 16)).use { it.readBytes() })
            require(all.int == 0x50483032) { "unknown history file" }
            fun dates() = List(all.int) { val n = all.int; "%04d-%02d-%02d".format(java.util.Locale.ROOT, n / 10000, n / 100 % 100, n % 100) }
            val days = dates(); val weeks = dates()
            val n = all.int
            val ids = IntArray(n) { all.int }; val offs = IntArray(n) { all.int }
            val body = ByteArray(all.int).also { all.get(it) }
            return History(days, weeks, ids, offs, body)
        }
    }
}
