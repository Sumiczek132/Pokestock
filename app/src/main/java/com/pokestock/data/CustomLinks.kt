package com.pokestock.data

/**
 * Hand-made cards matched to the real card once the card list has it, so they get a picture and a live price.
 * Chinese cards are matched by set and number; jumbo cards that came over from Collectr by the list below: custom card id to "cardKey|variant".
 */
object CustomLinks {
    private val JUMBO = mapOf(
        "cjumbo-cards-196-charizard-ex" to "EN:svp:196|lenticular~jumbo",
        "cjumbo-cards-018-cyclizar-ex" to "EN:svp:018|holo~jumbo",
        "cjumbo-cards-100-grafaiai-ex-sv-scarlet-violet-promo-cards" to "EN:svp:100|holo~jumbo",
        "cjumbo-cards-099-greninja-ex-099-30th-celebration" to "EN:mep:099|holo~jumbo",
        "cjumbo-cards-034-162-incineroar-ex-034-162" to "EN:sv05:034|holo~jumbo",
        "cjumbo-cards-028-086-kyurem-ex-black-bolt" to "EN:sv10.5b:028|holo~jumbo",
        "cjumbo-cards-051-131-lucario-ex-prismatic-evolutions-stamp" to "EN:sv08.5:051|holo~jumbo",
        "cjumbo-cards-082-131-lugia-ex-prismatic-evolutions-stamped" to "EN:sv08.5:082|holo+set-logo~jumbo",
        "cjumbo-cards-025-mega-kangaskhan-ex-025" to "EN:mep:025|lenticular~jumbo",
        "cjumbo-cards-011-mega-latias-ex-011" to "EN:mep:011|lenticular~jumbo",
        "cjumbo-cards-012-mega-lucario-ex-012" to "EN:mep:012|holo~jumbo",
        "cjumbo-cards-013-mega-venusaur-ex-013" to "EN:mep:013|lenticular~jumbo",
        "cjumbo-cards-105-142-melmetal-ex-stellar-crown-stamped" to "EN:sv07:105|holo+set-logo~jumbo",
        "cjumbo-cards-swsh290-morpeko-v-swsh287" to "EN:swshp:SWSH287|holo~jumbo",
        "cjumbo-cards-58-102-pikachu-25th-anniversary" to "EN:base1:58|normal+25th-anniversary~jumbo",
        "cjumbo-cards-pikachu-at-the-museum" to "EN:mep:Museum|normal~jumbo",
        "cjumbo-cards-076-131-snorlax-ex-prismatic-evolution-stamped" to "EN:sv08.5:076|holo~jumbo",
        "cjumbo-cards-100-sylveon-ex-100-30th-celebration" to "EN:mep:100|holo~jumbo",
        "cjumbo-cards-205-team-rocket-s-mewtwo-ex" to "EN:svp:205|holo~jumbo",
        "cjumbo-cards-208-victini" to "EN:svp:208|holo~jumbo",
    )

    /** The real "cardKey|variant" for a custom card, once the card list has that version. */
    fun target(cat: Catalog, customId: String, card: CustomCard? = null): String? {
        val to = JUMBO[customId] ?: return card?.takeIf { it.lang == "ZH" }?.let { chinese(cat, it) }
        val c = cat.byKey[to.substringBefore('|')] ?: return null
        return to.takeIf { c.variants.any { v -> v.key == to.substringAfter('|') } }
    }

    private fun plain(s: String) = s.lowercase().replace("volume", "vol").filter { it.isLetterOrDigit() }

    /**
     * The real Chinese card with the same set, number and name. The set goes by name ("Gem Pack Vol. 3"), code ("CBB3C"),
     * or for promos the code after the number ("024/SV-P"). Anything not certain stays as you entered it.
     */
    private fun chinese(cat: Catalog, c: CustomCard): String? {
        val num = c.number.substringBefore('/').trim(); val after = c.number.substringAfter('/', "").trim()
        if (num.isEmpty()) return null
        val set = cat.sets.filter { s -> !s.custom && s.lang == "ZH" && (plain(s.name) == plain(c.set) || s.id.equals(c.set.trim(), true) || (after.any { it.isLetter() } && s.id.equals(after, true))) }.singleOrNull() ?: return null
        val card = set.cards.singleOrNull { it.localId.trimStart('0') == num.trimStart('0') } ?: return null
        if (plain(c.name.substringBefore('(')) != plain(card.name)) return null
        val v = card.variants.singleOrNull()?.key ?: card.variants.firstOrNull { it.key == c.variants.singleOrNull() }?.key ?: return null
        return "${card.key}|$v"
    }

    fun isJumbo(c: Card, variant: String) = variant.endsWith("~jumbo") || (c.custom && (c.set.name.contains("jumbo", true) || c.set.name.contains("oversize", true)))
}
