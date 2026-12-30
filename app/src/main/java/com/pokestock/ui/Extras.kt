package com.pokestock.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pokestock.data.AppState
import com.pokestock.data.Binder
import com.pokestock.data.Card
import com.pokestock.data.CollectionStore
import com.pokestock.data.CustomLinks
import com.pokestock.data.Labels
import com.pokestock.data.Milestones
import com.pokestock.data.PictureSaver
import com.pokestock.data.pounds
import kotlinx.coroutines.delay
import kotlin.random.Random

/** Shows for a few seconds after an add, remove or trade. */
@Composable
fun UndoBar(modifier: Modifier = Modifier) {
    @Suppress("UNUSED_VARIABLE") val v = AppState.version
    val p = P
    val u = AppState.store.lastUndo ?: return
    var goneAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(u) {
        delay(maxOf(0L, CollectionStore.UNDO_MS - (System.currentTimeMillis() - u.at)))
        goneAt = u.at
    }
    if (goneAt == u.at || System.currentTimeMillis() - u.at > CollectionStore.UNDO_MS) return
    Row(modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.fg).padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(u.label, color = p.bg, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(vertical = 14.dp))
        Text("Undo", color = p.bg, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp))
            .clickable { AppState.store.undo() }.padding(horizontal = 14.dp, vertical = 12.dp))
    }
}

/** Confetti and a card for a finished page (short) or a finished binder (longer, tap to close). Never blocks a page. */
@Composable
fun MilestoneOverlay() {
    val party = Milestones.party ?: return
    val p = P
    val haptic = LocalHapticFeedback.current
    val fall = remember(party) { Animatable(0f) }
    val length = if (party.big) 6000 else 2800
    LaunchedEffect(party) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        fall.animateTo(1f, tween(length, easing = LinearEasing))
        if (Milestones.party == party) Milestones.party = null
    }
    val colors = listOf(p.accent, p.up, p.want, p.down, p.fg)
    val bits = remember(party) { val r = Random(party.at); List(if (party.big) 140 else 60) { FloatArray(6) { r.nextFloat() } } }
    Box(Modifier.fillMaxSize().then(if (party.big) Modifier.background(p.bg.copy(alpha = 0.7f)).clickable { Milestones.party = null } else Modifier), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            bits.forEachIndexed { i, b ->
                val t = fall.value * (1.1f + b[1] * 0.9f) - b[2] * 0.35f
                if (t < 0f || t > 1.1f) return@forEachIndexed
                val x = (b[0] + kotlin.math.sin((t * 6 + b[3] * 6).toDouble()).toFloat() * 0.04f) * size.width
                val c = Offset(x, t * size.height)
                rotate(t * 720 * (b[4] - 0.5f) + b[5] * 360, c) { drawRect(colors[i % colors.size], c, Size(7.dp.toPx(), 12.dp.toPx())) }
            }
        }
        Column(Modifier.padding(32.dp).clip(RoundedCornerShape(18.dp)).background(p.surface).border(2.dp, p.accent, RoundedCornerShape(18.dp))
            .padding(horizontal = 26.dp, vertical = if (party.big) 26.dp else 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(party.title, color = p.fg, textAlign = TextAlign.Center, style = if (party.big) Type.display else Type.title)
            Text(party.sub, color = p.muted, textAlign = TextAlign.Center, fontSize = 14.sp)
        }
    }
}

/** Button that saves a list's pictures for offline, showing progress while it works. */
@Composable
fun SavePicturesButton(key: String, cards: List<Card>, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val say = toast()
    val busy = PictureSaver.key == key
    val saved = remember(key, cards, PictureSaver.key) { PictureSaver.saved(ctx, key, cards) }
    ActionButton(Icons.Outlined.Download, when {
        busy -> "Saving ${PictureSaver.done}/${PictureSaver.total} · Stop"
        saved -> "Pictures saved ✓"
        else -> "Save pictures"
    }, modifier) { if (busy) PictureSaver.stop() else PictureSaver.start(ctx, key, cards) { say(it) } }
}

/** What's left to buy for a binder: the total, cheapest first, and what a budget would get. */
@Composable
fun FinishScreen(setKey: String) {
    val p = P
    val set = AppState.catalog.setByKey[setKey] ?: run { Nav.page = null; return }
    val v = AppState.version
    val prices = AppState.prices
    val mode = Binder.modeOf(set).ifEmpty { "base" }
    var budget by rememberSaveable { mutableStateOf("") }
    val missing = remember(v, prices, setKey, mode) {
        Binder.pockets(set, mode).filter { !it.owned }.map { it to AppState.unitPrice(it.card, it.variant)?.takeIf { pr -> pr > 0 } }
    }
    val priced = remember(missing) { missing.filter { it.second != null }.sortedBy { it.second } }
    val unpriced = missing.filter { it.second == null }
    val total = priced.sumOf { it.second!!.toLong() }
    val limit = parsePounds(budget)?.takeIf { it > 0 }
    // Cheapest first always gets the most cards for the money.
    var spent = 0L
    val list = if (limit == null) priced else priced.takeWhile { spent += it.second!!; spent <= limit }
    val cost = list.sumOf { it.second!!.toLong() }
    val have = Binder.slots(set, mode, AppState.catalog).size - missing.size
    Column(Modifier.fillMaxSize().background(p.bg).statusBarsPadding().navigationBarsPadding().imePadding()) {
        PageHeader("Finish ${set.name}") { Nav.closePage() }
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 90.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (missing.isEmpty()) { EmptyState("Nothing left to buy. This binder's complete!"); return@Column }
                    Label("To finish the ${Binder.modeName(mode).lowercase()}")
                    Text(pounds(total), style = Type.value, color = p.fg)
                    Sub("${priced.size} cards at Cardmarket prices, before postage." + if (unpriced.isNotEmpty()) " ${unpriced.size} more have no price, listed at the end." else "")
                    Label("I've got to spend")
                    ChipRow {
                        Chip("All of it", limit == null) { budget = "" }
                        listOf("5", "10", "20", "50", "100").forEach { b -> Chip("£$b", budget == b) { budget = b } }
                    }
                    MoneyField(budget, "Or type an amount", { budget = it.take(8) }, Modifier.fillMaxWidth())
                    if (limit != null) Panel {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(if (list.isEmpty()) "Not enough for the cheapest one" else "${list.size} card${if (list.size == 1) "" else "s"} for ${pounds(cost)}", style = Type.title, color = p.fg)
                            Sub(if (list.isEmpty()) "It's ${pounds(priced.firstOrNull()?.second)}." else {
                                val n = have + missing.size
                                "Takes the binder from ${have * 100 / n}% to ${(have + list.size) * 100 / n}%, with ${pounds(limit - cost)} left over."
                            })
                        }
                    }
                    if (list.isNotEmpty()) Btn("Share this list", Modifier.fillMaxWidth()) {
                        Nav.share = ShareRequest("${set.name}: to buy", list.map { (pk, pr) -> ShareItem(pk.card, "${pk.card.set.name} ${pk.card.numberLabel} · ${Labels.variantLabel(pk.card, pk.variant)}", pr) })
                    }
                    SectionHead("Cheapest first", "${list.size}")
                }
            }
            itemsIndexed(list, key = { i, x -> "$i|${x.first.card.key}|${x.first.variant}" }) { _, (pk, pr) -> VersionRow(pk.card, pk.variant, 0, pr) }
            if (limit == null && unpriced.isNotEmpty()) {
                item { SectionHead("No price yet", "${unpriced.size}") }
                itemsIndexed(unpriced, key = { i, x -> "n$i|${x.first.card.key}|${x.first.variant}" }) { _, (pk, _) -> VersionRow(pk.card, pk.variant, 0, null) }
            }
        }
    }
}

/** One version of a card with its price, owned or not. */
@Composable
private fun VersionRow(card: Card, variant: String, qty: Int, price: Int?) {
    val p = P
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(12.dp)).clickable { Nav.openCard(card.key, variant) }.padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        CardArt(card, Modifier.width(44.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(card.name, style = Type.strong, color = p.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Sub("${card.set.name} · ${card.numberLabel}", maxLines = 1)
            Text(Labels.variantLabel(card, variant), style = Type.mono, color = p.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PriceText(price)
            if (qty > 0) Badge("×$qty") else Badge("Missing", "none")
        }
    }
}

data class Jumbo(val card: Card, val variant: String, val qty: Int, val price: Int?)

fun jumbos(): List<Jumbo> = AppState.catalog.sets.flatMap { s ->
    s.cards.flatMap { c -> AppState.versionsOf(c).filter { CustomLinks.isJumbo(c, it) }.map { k ->
        Jumbo(c, k, AppState.store.qty(c.key, k) + AppState.store.slabsOf(c.key, k).size, AppState.unitPrice(c, k)?.takeIf { it > 0 })
    } }
}

/** Every jumbo card in one place, yours first. */
@Composable
fun JumboList() {
    val p = P
    val v = AppState.version
    val all = remember(v, AppState.prices, AppState.catalog) { jumbos() }
    var show by rememberSaveable { mutableStateOf("owned") }
    val mine = all.filter { it.qty > 0 }
    val list = remember(all, show) {
        all.filter { when (show) { "owned" -> it.qty > 0; "missing" -> it.qty == 0; else -> true } }
            .sortedWith(compareByDescending<Jumbo> { it.qty > 0 }.thenByDescending { if (show == "owned") "" else it.card.set.date }.thenByDescending { it.price ?: -1 })
    }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
        item {
            Row(Modifier.clickable { Nav.openSet = null }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("‹", fontSize = 26.sp, color = p.fg); Spacer(Modifier.width(10.dp)); Sub("Collection")
            }
            Text("Jumbo cards", style = Type.display, color = p.fg)
            Gap(10.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Stat("${mine.size}", "different jumbos", Modifier.weight(1f))
                Stat("${mine.sumOf { it.qty }}", "copies", Modifier.weight(1f))
                Stat(pounds(mine.sumOf { (it.price ?: 0).toLong() * it.qty }), "value", Modifier.weight(1f))
            }
            Gap(10.dp)
            Segmented(listOf("owned" to "Mine", "missing" to "Missing", "all" to "All ${all.size}"), show) { show = it }
            Gap(6.dp)
            if (list.isEmpty()) EmptyState(if (show == "owned") "No jumbos yet. Look under All for the ones that exist." else "You've got every one!")
        }
        items(list, key = { it.card.key + "|" + it.variant }) { VersionRow(it.card, it.variant, it.qty, it.price) }
    }
}
