package com.pokestock.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/** A value with the time it was last changed, so two phones can merge (latest change wins). */
data class Stamped<T>(val v: T, val t: Long)

/** What one phone has added or taken away since [Item.base] was set. [seq] counts its changes, so the newest is known. */
data class Move(val net: Int, val seq: Int)

/**
 * Copies owned of one version. Instead of only the final number, it keeps what each phone added or removed on top of
 * a shared starting count, so when both phones add the same card before syncing, both copies count.
 * [epoch] is when the starting count was set; a restore sets a new one, which replaces everything before it.
 */
data class Item(
    val q: Int, val added: String, val t: Long,
    val epoch: Long = t, val base: Int = q, val moves: Map<String, Move> = emptyMap(),
) {
    private val raw get() = base + moves.values.sumOf { it.net }

    /** The same card with a new count, recorded as this phone's own change. */
    fun changeTo(newQ: Int, device: String, now: Long): Item {
        val target = maxOf(0, newQ); val m = moves[device] ?: Move(0, 0)
        return Item(target, added, maxOf(now, t + 1), epoch, base, moves + (device to Move(m.net + target - raw, m.seq + 1)))
    }

    /** Both phones' view of this card combined. */
    fun merge(o: Item): Item {
        if (epoch != o.epoch) return if (epoch > o.epoch) this else o
        val b = maxOf(base, o.base)
        val m = HashMap(moves)
        o.moves.forEach { (d, mv) -> val mine = m[d]; if (mine == null || mv.seq > mine.seq) m[d] = mv }
        return Item(maxOf(0, b + m.values.sumOf { it.net }), listOf(added, o.added).filter { it.isNotEmpty() }.minOrNull() ?: "", maxOf(t, o.t), epoch, b, m)
    }

    /** Adds the copies of [o] to this one, keeping each phone's changes, for moving a card to a corrected version. */
    fun absorb(o: Item): Item {
        val m = HashMap(moves)
        o.moves.forEach { (d, mv) -> val mine = m[d]; m[d] = if (mine == null) mv else Move(mine.net + mv.net, mine.seq + mv.seq) }
        return Item(q + o.q, listOf(added, o.added).filter { it.isNotEmpty() }.minOrNull() ?: "", maxOf(t, o.t) + 1, maxOf(epoch, o.epoch) + 1, base + o.base, m)
    }

    fun emptied() = Item(0, added, t + 1, epoch + 1, 0)

    companion object { val NONE = Item(0, "", 0) }
}

data class Slab(
    val id: String, val card: String, val variant: String, val company: String, val grade: Double,
    val price: Int, // pence, -1 = not set
    val added: String, val t: Long, val deleted: Boolean = false,
)

data class CustomCard(
    val id: String, val lang: String, val set: String, val number: String, val name: String,
    val rarity: String, val dex: Int, val variants: List<String>, val t: Long, val deleted: Boolean = false,
) {
    val key get() = "CU:$id"
}

/**
 * Everything personal: owned copies, slabs, binder, wants, price overrides and custom cards.
 * This document is the backup file, the import format and the sync format.
 */
class CollectionDoc {
    val items = HashMap<String, Item>()                 // "cardKey|variant"
    val slabs = HashMap<String, Slab>()
    val binder = HashMap<Int, Stamped<String>>()        // dex -> cardKey ("" = empty)
    val slotWants = HashMap<String, Stamped<Boolean>>() // "dex|cardKey"
    val wish = HashMap<String, Stamped<Boolean>>()      // cardKey
    val overrides = HashMap<String, Stamped<Int>>()     // "cardKey|variant" -> pence, -1 = removed
    val custom = HashMap<String, CustomCard>()
    val trade = HashMap<String, Stamped<Int>>()          // "cardKey|variant" -> copies in the trade binder
    val tradeSlab = HashMap<String, Stamped<Boolean>>()  // slab id -> in the trade binder
    val trades = HashMap<String, Stamped<String>>()      // trade id -> record (JSON text)
    val binderMode = HashMap<String, Stamped<String>>()  // set key -> "base" | "base_rh" | "master" | "" (not a binder)
    val alerts = HashMap<String, Stamped<Int>>()         // "cardKey|variant" -> alert below this many pence (-1 = off)

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("format", "pokestock"); o.put("v", 1); o.put("saved", System.currentTimeMillis())
        o.put("items", JSONObject().apply { items.forEach { (k, i) ->
            val a = JSONArray().put(i.q).put(i.added).put(i.t)
            if (i.epoch != i.t || i.base != i.q || i.moves.isNotEmpty())
                a.put(i.epoch).put(i.base).put(JSONObject().apply { i.moves.forEach { (d, m) -> put(d, JSONArray().put(m.net).put(m.seq)) } })
            put(k, a)
        } })
        o.put("slabs", JSONObject().apply {
            slabs.forEach { (k, s) ->
                put(k, JSONObject().put("c", s.card).put("v", s.variant).put("co", s.company).put("gr", s.grade)
                    .put("p", s.price).put("a", s.added).put("t", s.t).put("d", if (s.deleted) 1 else 0))
            }
        })
        o.put("binder", JSONObject().apply { binder.forEach { (k, s) -> put(k.toString(), JSONArray().put(s.v).put(s.t)) } })
        o.put("slot", JSONObject().apply { slotWants.forEach { (k, s) -> put(k, JSONArray().put(if (s.v) 1 else 0).put(s.t)) } })
        o.put("wish", JSONObject().apply { wish.forEach { (k, s) -> put(k, JSONArray().put(if (s.v) 1 else 0).put(s.t)) } })
        o.put("ovr", JSONObject().apply { overrides.forEach { (k, s) -> put(k, JSONArray().put(s.v).put(s.t)) } })
        o.put("trade", JSONObject().apply { trade.forEach { (k, s) -> put(k, JSONArray().put(s.v).put(s.t)) } })
        o.put("tradeSlab", JSONObject().apply { tradeSlab.forEach { (k, s) -> put(k, JSONArray().put(if (s.v) 1 else 0).put(s.t)) } })
        o.put("trades", JSONObject().apply { trades.forEach { (k, s) -> put(k, JSONArray().put(s.v).put(s.t)) } })
        o.put("binderMode", JSONObject().apply { binderMode.forEach { (k, s) -> put(k, JSONArray().put(s.v).put(s.t)) } })
        o.put("alerts", JSONObject().apply { alerts.forEach { (k, s) -> put(k, JSONArray().put(s.v).put(s.t)) } })
        o.put("custom", JSONObject().apply {
            custom.forEach { (k, c) ->
                put(k, JSONObject().put("lang", c.lang).put("set", c.set).put("num", c.number).put("name", c.name)
                    .put("rar", c.rarity).put("dex", c.dex).put("vars", JSONArray(c.variants)).put("t", c.t).put("d", if (c.deleted) 1 else 0))
            }
        })
        return o
    }

    /**
     * Merge another document in. Copies owned add up what both phones did; for everything else the most recent
     * change wins. Returns number of changes taken.
     */
    fun merge(other: CollectionDoc): Int {
        var n = 0
        fun <V> take(mine: HashMap<String, V>, theirs: Map<String, V>, t: (V) -> Long) {
            theirs.forEach { (k, v) -> val m = mine[k]; if (m == null || t(v) > t(m)) { mine[k] = v; n++ } }
        }
        other.items.forEach { (k, v) ->
            val m = items[k]
            val x = m?.merge(v) ?: v
            if (x != m) { items[k] = x; if (x.q != (m?.q ?: 0)) n++ }
        }
        take(slabs, other.slabs) { it.t }
        take(slotWants, other.slotWants) { it.t }
        take(wish, other.wish) { it.t }
        take(overrides, other.overrides) { it.t }
        take(custom, other.custom) { it.t }
        take(trade, other.trade) { it.t }
        take(tradeSlab, other.tradeSlab) { it.t }
        take(trades, other.trades) { it.t }
        take(binderMode, other.binderMode) { it.t }
        take(alerts, other.alerts) { it.t }
        other.binder.forEach { (k, v) -> val m = binder[k]; if (m == null || v.t > m.t) { binder[k] = v; n++ } }
        return n
    }

    companion object {
        fun fromJson(o: JSONObject): CollectionDoc {
            require(o.optString("format") == "pokestock") { "This isn't a Pokestock file" }
            val d = CollectionDoc()
            o.optJSONObject("items")?.let { j -> j.keys().forEach { k -> val a = j.getJSONArray(k); 
                val q = a.getInt(0); val t = a.getLong(2)
                d.items[k] = if (a.length() < 6) Item(q, a.optString(1), t) else {
                    val mv = HashMap<String, Move>(); val mj = a.getJSONObject(5)
                    mj.keys().forEach { dev -> val m = mj.getJSONArray(dev); mv[dev] = Move(m.getInt(0), m.getInt(1)) }
                    Item(q, a.optString(1), t, a.getLong(3), a.getInt(4), mv)
                }
            } }
            o.optJSONObject("slabs")?.let { j ->
                j.keys().forEach { k ->
                    val s = j.getJSONObject(k)
                    d.slabs[k] = Slab(k, s.getString("c"), s.getString("v"), s.getString("co"), s.getDouble("gr"), s.optInt("p", -1),
                        s.optString("a"), s.getLong("t"), s.optInt("d") == 1)
                }
            }
            o.optJSONObject("binder")?.let { j -> j.keys().forEach { k -> val a = j.getJSONArray(k); d.binder[k.toInt()] = Stamped(a.getString(0), a.getLong(1)) } }
            o.optJSONObject("slot")?.let { j -> j.keys().forEach { k -> val a = j.getJSONArray(k); d.slotWants[k] = Stamped(a.getInt(0) == 1, a.getLong(1)) } }
            o.optJSONObject("wish")?.let { j -> j.keys().forEach { k -> val a = j.getJSONArray(k); d.wish[k] = Stamped(a.getInt(0) == 1, a.getLong(1)) } }
            o.optJSONObject("ovr")?.let { j -> j.keys().forEach { k -> val a = j.getJSONArray(k); d.overrides[k] = Stamped(a.getInt(0), a.getLong(1)) } }
            o.optJSONObject("trade")?.let { j -> j.keys().forEach { k -> val a = j.getJSONArray(k); d.trade[k] = Stamped(a.getInt(0), a.getLong(1)) } }
            o.optJSONObject("tradeSlab")?.let { j -> j.keys().forEach { k -> val a = j.getJSONArray(k); d.tradeSlab[k] = Stamped(a.getInt(0) == 1, a.getLong(1)) } }
            o.optJSONObject("trades")?.let { j -> j.keys().forEach { k -> val a = j.getJSONArray(k); d.trades[k] = Stamped(a.getString(0), a.getLong(1)) } }
            o.optJSONObject("binderMode")?.let { j -> j.keys().forEach { k -> val a = j.getJSONArray(k); d.binderMode[k] = Stamped(a.getString(0), a.getLong(1)) } }
            o.optJSONObject("alerts")?.let { j -> j.keys().forEach { k -> val a = j.getJSONArray(k); d.alerts[k] = Stamped(a.getInt(0), a.getLong(1)) } }
            o.optJSONObject("custom")?.let { j ->
                j.keys().forEach { k ->
                    val c = j.getJSONObject(k)
                    val vars = c.optJSONArray("vars")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: listOf("normal")
                    d.custom[k] = CustomCard(k, c.optString("lang", "EN"), c.optString("set"), c.optString("num"), c.optString("name"),
                        c.optString("rar"), c.optInt("dex"), vars, c.getLong("t"), c.optInt("d") == 1)
                }
            }
            return d
        }

        fun load(file: File): CollectionDoc =
            if (file.exists()) fromJson(JSONObject(file.readText())) else CollectionDoc()
    }
}

/** Reads and changes the collection. Every change bumps [version] so the screens redraw. */
class CollectionStore(private val file: File, val doc: CollectionDoc, private val device: String = "a", private val onChange: () -> Unit) {

    private fun now() = System.currentTimeMillis()
    private fun today() = LocalDate.now().toString()

    fun qty(cardKey: String, variant: String): Int = doc.items["$cardKey|$variant"]?.q ?: 0

    private var ownIndex: HashMap<String, HashMap<String, Int>>? = null
    private var slabIndex: HashMap<String, MutableList<Slab>>? = null
    private fun buildIndex() {
        val o = HashMap<String, HashMap<String, Int>>()
        for ((k, i) in doc.items) if (i.q > 0) o.getOrPut(k.substringBefore('|')) { HashMap() }[k.substringAfter('|')] = i.q
        val s = HashMap<String, MutableList<Slab>>()
        for (x in doc.slabs.values) if (!x.deleted) s.getOrPut(x.card) { ArrayList() }.add(x)
        ownIndex = o; slabIndex = s
    }
    /** Raw copies you own of each version of a card. */
    fun ownedVariants(cardKey: String): Map<String, Int> { if (ownIndex == null) buildIndex(); return ownIndex!![cardKey] ?: emptyMap() }
    fun slabsOf(cardKey: String, variant: String? = null): List<Slab> {
        if (slabIndex == null) buildIndex()
        val l = slabIndex!![cardKey] ?: return emptyList()
        return if (variant == null) l else l.filter { it.variant == variant }
    }
    fun allSlabs(): List<Slab> = doc.slabs.values.filter { !it.deleted }

    /** Raw copies plus slabs, all versions. */
    fun total(cardKey: String): Int = ownedVariants(cardKey).values.sum() + slabsOf(cardKey).size

    fun setQty(cardKey: String, variant: String, q: Int) {
        val k = "$cardKey|$variant"
        act({ d -> val n = d.items[k] ?: 0; if (n == 0) null else (if (n > 0) "Added " else "Removed ") + name(cardKey) + if (Math.abs(n) > 1) " ×${Math.abs(n)}" else "" }, "qty:$k") { put(k, q) }
    }

    private fun put(k: String, q: Int) {
        val old = doc.items[k] ?: Item.NONE
        doc.items[k] = (if (old.added.isEmpty()) old.copy(added = today()) else old).changeTo(q, device, now())
    }

    private fun name(cardKey: String) = AppState.catalog.byKey[cardKey]?.name ?: "card"

    // ---------- undo ----------
    /** What an action changed: count changes, and how to put everything else back. */
    class Diff(val items: Map<String, Int>, val rest: List<() -> Unit>)
    class Undo(val label: String, val at: Long, val mergeKey: String?, val diff: Diff)
    /** The last add, remove or trade, which can still be undone. */
    var lastUndo: Undo? = null; private set
    /** Told about copies you now have that you had none of before, and newly filled Pokédex slots. */
    var onGain: (cards: List<String>, slots: List<Int>) -> Unit = { _, _ -> }
    private var depth = 0

    /** Runs a change as one step that can be undone. Steps inside another step count as part of it. */
    fun step(label: String, change: () -> Unit) = act({ label }, null, change)

    private fun act(label: (Diff) -> String?, mergeKey: String?, change: () -> Unit) {
        if (depth > 0) { change(); return }
        val items = HashMap(doc.items); val slabs = HashMap(doc.slabs); val trade = HashMap(doc.trade); val tradeSlab = HashMap(doc.tradeSlab)
        val binder = HashMap(doc.binder); val mode = HashMap(doc.binderMode); val custom = HashMap(doc.custom); val trades = HashMap(doc.trades)
        depth++
        try { change() } finally { depth-- }
        val moved = HashMap<String, Int>()
        doc.items.forEach { (k, v) -> val b = items[k]; if (b !== v) { val d = v.q - (b?.q ?: 0); if (d != 0) moved[k] = d } }
        val rest = ArrayList<() -> Unit>()
        fun <K, T> back(map: HashMap<K, Stamped<T>>, before: Map<K, Stamped<T>>, none: T) =
            map.forEach { (k, v) -> val b = before[k]; if (b !== v) rest.add { map[k] = Stamped(b?.v ?: none, now()) } }
        back(doc.trade, trade, 0); back(doc.tradeSlab, tradeSlab, false); back(doc.binder, binder, ""); back(doc.binderMode, mode, ""); back(doc.trades, trades, "")
        doc.slabs.forEach { (k, v) -> val b = slabs[k]; if (b !== v) rest.add { doc.slabs[k] = b?.copy(t = now()) ?: v.copy(deleted = true, t = now()) } }
        doc.custom.forEach { (k, v) -> val b = custom[k]; if (b !== v) rest.add { val c = b?.copy(t = now()) ?: v.copy(deleted = true, t = now()); doc.custom[k] = c; AppState.catalog.addCustom(c) } }
        val last = lastUndo?.takeIf { mergeKey != null && it.mergeKey == mergeKey && now() - it.at < UNDO_MS }
        val total = if (last == null) moved else HashMap(last.diff.items).also { m -> moved.forEach { (k, d) -> m.merge(k, d, Int::plus) } }
        val diff = Diff(total, (last?.diff?.rest ?: emptyList()) + rest)
        lastUndo = label(diff)?.let { Undo(it, now(), mergeKey, diff) }
        changed()
        val gained = moved.keys.filter { (items[it]?.q ?: 0) == 0 && (doc.items[it]?.q ?: 0) > 0 }
        val slots = doc.binder.filter { (k, v) -> v.v.isNotEmpty() && binder[k]?.v.isNullOrEmpty() }.keys.toList()
        if (gained.isNotEmpty() || slots.isNotEmpty()) onGain(gained, slots)
    }

    /** Puts back what the last step changed. Recorded as a new change, so it carries over to the other phone too. */
    fun undo() {
        val u = lastUndo ?: return
        lastUndo = null
        u.diff.items.forEach { (k, d) -> put(k, (doc.items[k]?.q ?: 0) - d) }
        // Newest first, so several changes to one thing end at the value it started with.
        u.diff.rest.asReversed().forEach { it() }
        changed()
    }
    fun forgetUndo() { lastUndo = null }

    fun grade(cardKey: String, variant: String, company: String, grade: Double, price: Int) {
        val q = qty(cardKey, variant)
        if (q <= 0) return
        step("Graded ${name(cardKey)}") {
        put("$cardKey|$variant", q - 1)
        val id = "s" + now().toString(36) + (0..999).random()
        doc.slabs[id] = Slab(id, cardKey, variant, company, grade, price, today(), now())
        }
    }

    fun crack(slabId: String) {
        val s = doc.slabs[slabId] ?: return
        step("Moved ${name(s.card)} back to raw") {
            doc.slabs[slabId] = s.copy(deleted = true, t = now())
            put("${s.card}|${s.variant}", qty(s.card, s.variant) + 1)
        }
    }

    fun setSlabPrice(slabId: String, pence: Int) {
        val s = doc.slabs[slabId] ?: return
        doc.slabs[slabId] = s.copy(price = pence, t = now())
        changed()
    }

    fun binderCard(dex: Int): String? = doc.binder[dex]?.v?.takeIf { it.isNotEmpty() }
    fun setBinder(dex: Int, cardKey: String?) = step(if (cardKey == null) "Emptied slot #$dex" else "${name(cardKey)} is in slot #$dex") { doc.binder[dex] = Stamped(cardKey ?: "", now()) }

    fun isSlotWant(dex: Int, cardKey: String) = doc.slotWants["$dex|$cardKey"]?.v == true
    fun slotWants(dex: Int): List<String> = doc.slotWants.filter { it.value.v && it.key.startsWith("$dex|") }.map { it.key.substringAfter('|') }
    fun toggleSlotWant(dex: Int, cardKey: String) { val k = "$dex|$cardKey"; doc.slotWants[k] = Stamped(doc.slotWants[k]?.v != true, now()); changed() }

    fun isWish(cardKey: String) = doc.wish[cardKey]?.v == true
    fun wishList(): List<String> = doc.wish.filter { it.value.v }.keys.toList()
    fun toggleWish(cardKey: String): Boolean { val on = !isWish(cardKey); doc.wish[cardKey] = Stamped(on, now()); changed(); return on }

    fun override(cardKey: String, variant: String): Int? = doc.overrides["$cardKey|$variant"]?.v?.takeIf { it >= 0 }
    fun setOverride(cardKey: String, variant: String, pence: Int?) { doc.overrides["$cardKey|$variant"] = Stamped(pence ?: -1, now()); changed() }

    fun addCustom(c: CustomCard) = step("Added ${c.name}") { doc.custom[c.id] = c }

    // ---------- set binders and alerts ----------
    fun binderMode(setKey: String): String = doc.binderMode[setKey]?.v ?: ""
    fun setBinderMode(setKey: String, mode: String) {
        if (mode.isEmpty()) step("Stopped tracking this binder") { doc.binderMode[setKey] = Stamped(mode, now()) }
        else { doc.binderMode[setKey] = Stamped(mode, now()); changed() }
    }
    fun alert(cardKey: String, variant: String): Int? = doc.alerts["$cardKey|$variant"]?.v?.takeIf { it > 0 }
    fun setAlert(cardKey: String, variant: String, pence: Int?) { doc.alerts["$cardKey|$variant"] = Stamped(pence ?: -1, now()); changed() }
    fun activeAlerts(): List<Pair<String, Int>> = doc.alerts.filter { it.value.v > 0 }.map { it.key to it.value.v }
    fun addOne(cardKey: String, variant: String) = setQty(cardKey, variant, qty(cardKey, variant) + 1)

    // ---------- trade binder ----------
    /** Copies of a version in the trade binder (never more than you own raw). */
    fun tradeQty(cardKey: String, variant: String): Int = minOf(doc.trade["$cardKey|$variant"]?.v ?: 0, qty(cardKey, variant))
    fun setTradeQty(cardKey: String, variant: String, q: Int) =
        step((if (q > tradeQty(cardKey, variant)) "Put in the trade binder: " else "Out of the trade binder: ") + name(cardKey)) { doc.trade["$cardKey|$variant"] = Stamped(maxOf(0, q), now()) }
    fun isTradeSlab(id: String) = doc.tradeSlab[id]?.v == true && doc.slabs[id]?.deleted == false
    fun setTradeSlab(id: String, on: Boolean) = step(if (on) "Slab put in the trade binder" else "Slab out of the trade binder") { doc.tradeSlab[id] = Stamped(on, now()) }
    /** Everything in the trade binder: ("cardKey|variant", copies) for raw cards. */
    fun tradeRaw(): List<Pair<String, Int>> = doc.trade.keys.mapNotNull { k ->
        val q = tradeQty(k.substringBefore('|'), k.substringAfter('|')); if (q > 0) k to q else null
    }
    fun tradeSlabs(): List<Slab> = allSlabs().filter { isTradeSlab(it.id) }

    /**
     * Completes a trade: removes the cards you gave (raw copies and slabs), adds what you got,
     * and keeps a record. Raw copies given also come out of the trade binder.
     */
    fun applyTrade(give: List<Pair<String, Int>>, giveSlabs: List<String>, get: List<Pair<String, Int>>, record: JSONObject) = step("Trade done") {
        val t = now()
        for ((k, n) in give) {
            val card = k.substringBefore('|'); val v = k.substringAfter('|')
            val have = qty(card, v)
            put(k, have - n)
            val inBinder = doc.trade[k]?.v ?: 0
            doc.trade[k] = Stamped(maxOf(0, inBinder - n), t)
        }
        for (id in giveSlabs) doc.slabs[id]?.let { doc.slabs[id] = it.copy(deleted = true, t = t); doc.tradeSlab[id] = Stamped(false, t) }
        for ((k, n) in get) {
            put(k, (doc.items[k]?.q ?: 0) + n)
        }
        val id = "t" + t.toString(36)
        doc.trades[id] = Stamped(record.toString(), t)
    }

    /**
     * Puts the collection back exactly as it was in [backup]. Everything is stamped as changed now,
     * so the restore also wins when the phones sync next (otherwise newer changes on the other phone would undo it).
     */
    fun restoreFrom(backup: CollectionDoc) {
        val t = now()
        fun <V> redo(mine: HashMap<String, V>, theirs: Map<String, V>, stamp: (V) -> V, empty: (V) -> V) {
            val keys = mine.keys + theirs.keys
            for (k in keys) { val b = theirs[k]; mine[k] = if (b != null) stamp(b) else empty(mine[k]!!) }
        }
        redo(doc.items, backup.items, { Item(it.q, it.added, t) }, { Item(0, it.added, t) })
        redo(doc.slabs, backup.slabs, { it.copy(t = t) }, { it.copy(deleted = true, t = t) })
        redo(doc.slotWants, backup.slotWants, { it.copy(t = t) }, { Stamped(false, t) })
        redo(doc.wish, backup.wish, { it.copy(t = t) }, { Stamped(false, t) })
        redo(doc.overrides, backup.overrides, { it.copy(t = t) }, { Stamped(-1, t) })
        redo(doc.custom, backup.custom, { it.copy(t = t) }, { it.copy(deleted = true, t = t) })
        redo(doc.trade, backup.trade, { it.copy(t = t) }, { Stamped(0, t) })
        redo(doc.tradeSlab, backup.tradeSlab, { it.copy(t = t) }, { Stamped(false, t) })
        redo(doc.binderMode, backup.binderMode, { it.copy(t = t) }, { Stamped("", t) })
        redo(doc.alerts, backup.alerts, { it.copy(t = t) }, { Stamped(-1, t) })
        backup.trades.forEach { (k, v) -> if (k !in doc.trades) doc.trades[k] = v }
        for (k in doc.binder.keys + backup.binder.keys) doc.binder[k] = Stamped(backup.binder[k]?.v ?: "", t)
        moveCorrected(AppState.catalog)
        lastUndo = null
        changed()
        flush()
    }

    fun mergeIn(other: CollectionDoc): Int {
        val n = doc.merge(other)
        val fixed = moveCorrected(AppState.catalog)
        // Even with nothing visibly new, the other phone's changes are now part of the counts.
        changed(); flush()
        return n
    }

    /** Moves copies saved under a finish the card database has since corrected. Returns how many entries moved. */
    fun reconcile(cat: Catalog): Int { val n = moveCorrected(cat); if (n > 0) { changed(); flush() }; return n }

    /**
     * New timestamps are the old ones plus one, not "now": both phones then make exactly the same change on their
     * own, and anything either phone changed later still wins when they sync.
     */
    private fun moveCorrected(cat: Catalog): Int {
        var n = 0
        fun target(k: String): String? {
            if (k.startsWith("CU:")) { val id = k.substringBefore('|').removePrefix("CU:"); return CustomLinks.target(cat, id, doc.custom[id]) }
            val c = cat.byKey[k.substringBefore('|')] ?: return null
            return Binder.correctedVariant(c, k.substringAfter('|'))?.let { "${c.key}|$it" }
        }
        for (k in doc.items.keys.toList()) {
            val old = doc.items[k]!!; if (old.q <= 0) continue
            val to = target(k) ?: continue
            doc.items[to] = (doc.items[to] ?: Item(0, "", 0)).absorb(old)
            doc.items[k] = old.emptied()
            n++
        }
        for (k in doc.trade.keys.toList()) {
            val old = doc.trade[k]!!; if (old.v <= 0) continue
            val to = target(k) ?: continue
            val cur = doc.trade[to]
            doc.trade[to] = Stamped(old.v + (cur?.v ?: 0), maxOf(old.t, cur?.t ?: 0) + 1)
            doc.trade[k] = Stamped(0, old.t + 1)
            n++
        }
        for (m in listOf(doc.overrides, doc.alerts)) for (k in m.keys.toList()) {
            val old = m[k]!!; if (old.v < 0) continue
            val to = target(k) ?: continue
            // A price copied from Collectr gives way to the live one; a price you typed in yourself stays.
            val copied = m === doc.overrides && k.startsWith("CU:") && doc.custom[k.substringBefore('|').removePrefix("CU:")]?.t == old.t &&
                (cat.byKey[to.substringBefore('|')]?.variants?.firstOrNull { it.key == to.substringAfter('|') }?.cm ?: 0) > 0
            if (!copied && (m[to]?.v ?: -1) < 0) m[to] = Stamped(old.v, maxOf(old.t, m[to]?.t ?: 0) + 1)
            m[k] = Stamped(-1, old.t + 1)
            n++
        }
        for ((id, s) in doc.slabs.entries.toList().map { it.key to it.value }) {
            if (s.deleted) continue
            val to = target("${s.card}|${s.variant}") ?: continue
            doc.slabs[id] = s.copy(card = to.substringBefore('|'), variant = to.substringAfter('|'), t = s.t + 1)
            n++
        }
        for (c in doc.custom.values.toList()) {
            if (c.deleted) continue
            val to = CustomLinks.target(cat, c.id, c)?.substringBefore('|') ?: continue
            doc.binder.entries.toList().forEach { (dex, b) -> if (b.v == c.key) doc.binder[dex] = Stamped(to, b.t + 1) }
            doc.wish[c.key]?.let { w -> if (w.v) { doc.wish[to] = Stamped(true, maxOf(w.t, doc.wish[to]?.t ?: 0) + 1); doc.wish[c.key] = Stamped(false, w.t + 1) } }
            val gone = c.copy(deleted = true, t = c.t + 1)
            doc.custom[c.id] = gone; cat.addCustom(gone)
            n++
        }
        return n
    }
    fun invalidate() { ownIndex = null; slabIndex = null }

    /** Safe from any thread: if a card is added while it's being read, it simply reads again. */
    fun exportJson(): String {
        repeat(5) { try { return doc.toJson().toString() } catch (_: ConcurrentModificationException) { Thread.sleep(40) } }
        return doc.toJson().toString()
    }

    // Saving: changes are written a moment after the last tap, off the main thread, so adding cards
    // quickly doesn't stutter. flush() writes straight away (leaving the app, after a sync or restore).
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val saveSoon = Runnable { val text = doc.toJson().toString(); io.execute { write(text) } }

    private fun write(text: String) {
        synchronized(this) {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            tmp.renameTo(file)
        }
    }

    fun save() { main.removeCallbacks(saveSoon); write(doc.toJson().toString()) }

    /** Writes any pending change now. */
    fun flush() = save()

    private fun changed() {
        ownIndex = null; slabIndex = null
        main.removeCallbacks(saveSoon); main.postDelayed(saveSoon, 600)
        onChange()
    }

    companion object { const val UNDO_MS = 6000L }
}
