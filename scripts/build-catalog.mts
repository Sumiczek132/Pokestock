// Builds the Pokestock card catalogue from a checkout of tcgdex/cards-database.
// Usage: npx tsx scripts/build-catalog.mts <cards-database dir> <out.json> [datas.json] [pokemon-tcg-data dir]
// Pictures come from TCGdex; English cards TCGdex has no picture for fall back to pokemontcg.io.
// Output is compact JSON the app loads into SQLite.
import fs from 'node:fs'
import { createHash } from 'node:crypto'
import path from 'node:path'
import { pathToFileURL } from 'node:url'

const [, , dbDir, outFile, assetsFile, ptcgDir, cmProductsFile] = process.argv
if (!dbDir || !outFile) { console.error('usage: build-catalog <db dir> <out> [datas.json]'); process.exit(1) }

const species: string[] = JSON.parse(fs.readFileSync(path.join(path.dirname(new URL(import.meta.url).pathname), '..', 'data', 'species.json'), 'utf8'))
const jaNames: Record<string, string> = JSON.parse(fs.readFileSync(path.join(path.dirname(new URL(import.meta.url).pathname), '..', 'data', 'ja-set-names.json'), 'utf8'))
let assets: any = null
if (assetsFile && fs.existsSync(assetsFile)) assets = JSON.parse(fs.readFileSync(assetsFile, 'utf8'))

// Second picture source (English only): pokemontcg.io set and card data.
const ptcgSets: any[] = ptcgDir && fs.existsSync(path.join(ptcgDir, 'sets', 'en.json')) ? JSON.parse(fs.readFileSync(path.join(ptcgDir, 'sets', 'en.json'), 'utf8')) : []
const norm = (x: string) => x.toLowerCase().replace(/&/g, 'and').replace(/pokémon/g, 'pokemon').replace(/[^a-z0-9]/g, '')
const ptcgByName = new Map(ptcgSets.map(s => [norm(s.name), s]))
const ptcgById = new Map(ptcgSets.map(s => [s.id, s]))
const PTCG_ALIAS: Record<string, string> = { '30th-c': 'me55c', '30th': 'me55', 'mee': 'mee', 'sve': 'sve' }
function ptcgSetFor(id: string, name: string) {
  const guess = id.replace('.', 'pt').replace(/^sv0(\d)/, 'sv$1').replace(/^me0(\d)/, 'me$1')
  return ptcgById.get(PTCG_ALIAS[id] || '') || ptcgByName.get(norm(name)) || ptcgById.get(guess) || ptcgById.get(id)
}
const numKey = (n: string) => String(n).toUpperCase().replace(/^([A-Z]*)0*(\d)/, '$1$2')
function ptcgImages(setId: string): Map<string, [string, string]> {
  const m = new Map<string, [string, string]>()
  const f = ptcgDir ? path.join(ptcgDir, 'cards', 'en', setId + '.json') : ''
  if (!f || !fs.existsSync(f)) return m
  for (const c of JSON.parse(fs.readFileSync(f, 'utf8'))) if (c.images?.small) {
    const pics: [string, string] = [c.images.small, c.images.large || c.images.small]
    m.set(numKey(c.number), pics)
    // Also by name, for sets numbered differently in the two sources; a name seen twice can't be trusted.
    const nk = 'name:' + norm(c.name)
    m.set(nk, m.has(nk) ? ['', ''] : pics)
  }
  return m
}

// Cardmarket's product list gives English names for Japanese cards (trainers, items, named Pokémon).
const cmNames = new Map<number, string>()
const cmExp = new Map<number, number>()                    // product -> Cardmarket expansion
const cmByExpName = new Map<string, number[]>()            // "expansion|base name" -> products
if (cmProductsFile && fs.existsSync(cmProductsFile)) {
  try {
    const j = JSON.parse(fs.readFileSync(cmProductsFile, 'utf8'))
    for (const p of (j.products || j)) if (p?.idProduct && p?.name) {
      cmNames.set(p.idProduct, String(p.name))
      if (p.idExpansion) {
        cmExp.set(p.idProduct, p.idExpansion)
        const key = p.idExpansion + '|' + baseName(String(p.name))
        if (!cmByExpName.has(key)) cmByExpName.set(key, [])
        cmByExpName.get(key)!.push(p.idProduct)
      }
    }
  } catch (e) { console.error('Cardmarket product list unreadable', String(e).slice(0, 100)) }
}
/** Name reduced to letters and digits, so "Giovanni’s Exile" matches "Giovanni's Exile" and "Articuno GX" matches "Articuno-GX". */
function compact(n: string) {
  // Cardmarket adds the level on old cards ("Dialga Lv.68") and "Delta Species" on δ cards; the card list doesn't.
  return baseName(n.replace(/^Unown \[([A-Z!?])\]/i, 'Unown $1')).replace(/\blv\.?\s*\d+\b/g, '').replace(/\bdelta species\b/g, '')
    .normalize('NFKD').replace(/[\u0300-\u036f]/g, '').replace(/[^a-z0-9δ]/g, '')
}
const cmByExpCompact = new Map<string, number[]>()        // "expansion|compact name" -> products
for (const [id, exp] of cmExp) {
  const k = exp + '|' + compact(cmNames.get(id) || '')
  if (!cmByExpCompact.has(k)) cmByExpCompact.set(k, [])
  cmByExpCompact.get(k)!.push(id)
}
function baseName(n: string) { return n.replace(/\s*\[[^\]]*\]/g, '').replace(/\s*\([^)]*\)/g, '').trim().toLowerCase() }
/** The card number Cardmarket puts in a product name, e.g. "Quaxly (SSP 050)" -> 50. */
function cmNumber(n: string): number | null { const m = n.match(/\(([A-Z0-9-]+\s+)?([A-Z]*)0*(\d+)\)\s*$/); return m ? Number(m[3]) : null }
let cmChecked = 0, cmFixed = 0
const isPlain = (k: string) => !k.includes('+') && !k.includes('~')
/**
 * Cardmarket often has two products with the same name in a set (the normal card plus a later-listed stamped or
 * promo version) and the card database sometimes points the normal card at the wrong one (Quaxly SSP 050 showed
 * £12.89 instead of 3p). Cardmarket lists a set's cards in number order, so the right product is the one whose id
 * sits next to the neighbouring cards' ids.
 */
function fixSiblings(rows: any[], setCm: number) {
  if (!setCm || !cmExp.size) return
  const plainCm = (r: any) => { const v = r?.vs?.find((x: any) => isPlain(x[0]) && x[1]); return v ? v[1] as number : 0 }
  for (let i = 0; i < rows.length; i++) {
    const cm = plainCm(rows[i]); if (!cm || cmExp.get(cm) !== setCm) continue
    const sibs = (cmByExpName.get(setCm + '|' + baseName(cmNames.get(cm) || '')) || []).filter(id => id !== cm)
    if (!sibs.length) continue
    const near: number[] = []
    for (const j of [i - 2, i - 1, i + 1, i + 2]) { const n = plainCm(rows[j]); if (n && cmExp.get(n) === setCm) near.push(n) }
    if (near.length < 2) continue
    const dist = (id: number) => Math.min(...near.map(n => Math.abs(n - id)))
    const best = sibs.reduce((a, b) => dist(a) <= dist(b) ? a : b)
    if (dist(cm) > 20 && dist(best) <= 4) {
      for (const v of rows[i].vs) {
        if (isPlain(v[0]) && v[1] === cm) v[1] = best
        else if (!isPlain(v[0]) && v[1] === best) v[1] = cm   // the stamped version gets the other product
      }
      cmFixed++
    }
  }
}
/**
 * The card database sometimes points a version at the wrong Cardmarket product (e.g. a stamped promo instead of
 * the normal card, so a 5p common shows £12). If the product's number or expansion doesn't match the card,
 * look for the right product in the set's own expansion by name and number.
 */
function checkCm(cm: number, localId: string, cardName: string, setCm: number): number {
  if (!cm || !cmNames.size) return cm
  const n = Number((localId.match(/(\d+)/) || [])[1])
  if (!n) return cm
  cmChecked++
  const pname = cmNames.get(cm) || ''
  const pn = cmNumber(pname)
  const exp = cmExp.get(cm)
  // Keep it only when Cardmarket confirms it: same expansion and same number. Products missing from the
  // singles list (e.g. promo/stamped versions) count as unconfirmed.
  const wrongNumber = pn === null || pn !== n
  const wrongExp = setCm > 0 && exp !== setCm
  if (!wrongNumber && !wrongExp) return cm
  if (!setCm) return cm
  const cands = (cmByExpName.get(setCm + '|' + baseName(cardName)) || cmByExpName.get(setCm + '|' + baseName(pname)) || [])
    .filter(id => id !== cm && cmNumber(cmNames.get(id) || '') === n)
  if (cands.length) { cmFixed++; return cands[0] }
  return cm
}
// "Buddy-Buddy Poffin (M1S 081)" -> "Buddy-Buddy Poffin"; "Lopunny [Dashing Kick | Spiral Kick]" -> "Lopunny"
const cleanCm = (n: string) => n.replace(/\s*\[[^\]]*\]\s*$/, '').replace(/\s*\((?=[^)]*\d)[^)]*\)\s*$/, '').replace(/\s*-\s*[A-Z0-9-]+\s*\d+\s*$/, '').trim()
let jaNamed = 0

type Lang = 'EN' | 'JA'
const sets: any[] = []
const cards: any[] = []
const load = async (f: string) => (await import(pathToFileURL(path.resolve(f)).href)).default

function variantKey(v: any): string {
  let k = String(v.type || 'normal')
  if (v.foil) k += '-' + v.foil
  const stamps: string[] = Array.isArray(v.stamp) ? v.stamp : v.stamp ? [v.stamp] : []
  for (const s of stamps) k += '+' + s
  if (v.size && v.size !== 'standard') k += '~' + v.size
  return k
}
const localSort = (a: string, b: string) => {
  const na = /^\d+$/.test(a), nb = /^\d+$/.test(b)
  if (na && nb) return Number(a) - Number(b)
  if (na) return -1
  if (nb) return 1
  return a.localeCompare(b, 'en', { numeric: true })
}

async function walk(root: string, lang: Lang) {
  const nameKey = lang === 'EN' ? 'en' : 'ja'
  for (const serieFile of fs.readdirSync(root).filter(f => f.endsWith('.ts'))) {
    const serieDir = path.join(root, serieFile.slice(0, -3))
    if (!fs.existsSync(serieDir)) continue
    let serie: any
    try { serie = await load(path.join(root, serieFile)) } catch (e) { console.error('serie', serieFile, e); continue }
    if (serie.id === 'tcgp') continue // Pokémon TCG Pocket: digital only, not real cards
    for (const setFile of fs.readdirSync(serieDir).filter(f => f.endsWith('.ts'))) {
      const setDir = path.join(serieDir, setFile.slice(0, -3))
      if (!fs.existsSync(setDir)) continue
      let set: any
      try { set = await load(path.join(serieDir, setFile)) } catch (e) { console.error('set', setFile, e); continue }
      const setName = set.name?.[nameKey]
      if (!setName) continue // not released in this language
      const date = typeof set.releaseDate === 'string' ? set.releaseDate : (set.releaseDate?.[nameKey] || '')
      const files = fs.readdirSync(setDir).filter(f => f.endsWith('.ts'))
      const pset = lang === 'EN' ? ptcgSetFor(set.id, setName) : undefined
      const pimg = pset ? ptcgImages(pset.id) : new Map()
      const rows: any[] = []
      for (const cf of files) {
        let c: any
        try { c = await load(path.join(setDir, cf)) } catch (e) { console.error('card', setDir, cf, String(e).slice(0, 120)); continue }
        const localId = cf.slice(0, -3)
        const native = c.name?.[nameKey]
        if (!native) continue
        const dex = Array.isArray(c.dexId) ? Math.floor(Number(c.dexId[0]) || 0) : 0
        let name = native
        if (lang === 'JA') {
          name = dex >= 1 && dex <= species.length ? species[dex - 1] + (/ex$/i.test(native) ? ' ex' : '') : native
          const cmId = (Array.isArray(c.variants) ? c.variants.find((v: any) => v?.thirdParty?.cardmarket)?.thirdParty?.cardmarket : 0) || c.thirdParty?.cardmarket
          const en = cmId ? cmNames.get(cmId) : undefined
          if (en && /[A-Za-z]/.test(en)) { name = cleanCm(en) || name; jaNamed++ }
        }
        const vs: [string, number][] = []
        const seen = new Set<string>()
        let variants: any[] = []
        if (Array.isArray(c.variants)) variants = c.variants
        else if (c.variants && typeof c.variants === 'object') {
          const map: Record<string, string> = { normal: 'normal', reverse: 'reverse', holo: 'holo', firstEdition: '1st-edition', wPromo: 'promo-stamp' }
          for (const [k, on] of Object.entries(c.variants)) if (on && map[k]) variants.push({ type: map[k] })
        }
        for (const v of variants) {
          const k = variantKey(v)
          if (seen.has(k)) continue
          seen.add(k)
          const plain = !k.includes('+') && !k.includes('~')
          vs.push([k, plain ? checkCm(v.thirdParty?.cardmarket || 0, localId, native, set.thirdParty?.cardmarket || 0) : (v.thirdParty?.cardmarket || 0)])
        }
        if (!vs.length) {
          const r = String(c.rarity || '')
          vs.push([/^(common|uncommon|none|)$/i.test(r) ? 'normal' : 'holo', c.thirdParty?.cardmarket || 0])
        }
        let img: number | [string, string] = assets ? (assets[nameKey]?.[serie.id]?.[set.id]?.[localId] ? 1 : 0) : 1
        if (img === 0 && pimg.size) {
          const byNum = pimg.get(numKey(localId)), byName = pimg.get('name:' + norm(native))
          img = (byNum && byName && byNum[0] !== byName[0] && byName[0]) ? byName : (byNum || (byName && byName[0] ? byName : 0))
        }
        rows.push({ localId, name, rarity: c.rarity || '', dex, cat: c.category || '', vs, ja: lang === 'JA' && name !== native ? native : '', img })
      }
      if (!rows.length) continue
      rows.sort((a, b) => localSort(a.localId, b.localId))
      fixSiblings(rows, set.thirdParty?.cardmarket || 0)
      const si = sets.length
      sets.push({
        k: `${lang}:${set.id}`, lang, id: set.id, name: lang === 'JA' && jaNames[set.id] ? jaNames[set.id] : setName, nameEn: set.name?.en || (lang === 'JA' ? setName : ''),
        series: lang === 'EN' ? (serie.name?.en || serie.id) : (serie.name?.ja || serie.id), serieId: serie.id,
        date, total: set.cardCount?.official || 0, abbr: set.abbreviations?.official || '', cm: set.thirdParty?.cardmarket || 0,
        logo: pset?.images?.logo || (assets?.[nameKey]?.[serie.id]?.[set.id]?.logo ? `https://assets.tcgdex.net/${nameKey}/${serie.id}/${set.id}/logo.webp` : ''),
        symbol: pset?.images?.symbol || (assets?.univ?.[serie.id]?.[set.id]?.symbol ? `https://assets.tcgdex.net/univ/${serie.id}/${set.id}/symbol.webp` : ''),
      })
      for (const r of rows) cards.push([si, r.localId, r.name, r.rarity, r.dex, r.cat, r.vs, r.ja, r.img])
    }
  }
}

await walk(path.join(dbDir, 'data'), 'EN')
await walk(path.join(dbDir, 'data-asia'), 'JA')

/**
 * The card database leaves Cardmarket links out for whole sets (Scarlet & Violet base, Sword & Shield base...)
 * and odd cards (Giovanni's Exile in Hidden Fates), so those cards had no price. Fill them from Cardmarket's own
 * product list: same expansion, same name, and where a name appears more than once, in card-number order
 * (Cardmarket lists a set's cards in that order). Sets with no expansion link get one from their parent set
 * (Trainer Gallery, Shiny Vault...) or from the expansion most of their card names are in.
 */
let cmFilled = 0
const inferred: string[] = []
function fillMissing() {
  if (!cmExp.size) return
  const bySet = new Map<number, any[]>()
  cards.forEach(c => { if (sets[c[0]].lang === 'EN') { if (!bySet.has(c[0])) bySet.set(c[0], []); bySet.get(c[0])!.push(c) } })
  const used = new Set<number>()
  for (const c of cards) for (const v of c[6]) if (v[1]) used.add(v[1])
  const claimed = new Set<number>(sets.filter(s => s.lang === 'EN' && s.cm).map(s => s.cm))
  const byName = new Map<string, any>(sets.filter(s => s.lang === 'EN').map(s => [s.name.toLowerCase(), s]))
  const isPlain = (k: string) => !k.includes('+') && !k.includes('~')
  // Promos often only come in stamped versions ("normal+winner"); those count when the card has no plain one.
  const fillable = (c: any, k: string) => isPlain(k) || (!c[6].some((v: any) => isPlain(v[0])) && !k.includes('~'))
  const missing = (c: any) => c[6].some((v: any) => fillable(c, v[0])) && c[6].every((v: any) => !fillable(c, v[0]) || !v[1])
  // LV.X cards are named without it in the card list, with it on Cardmarket.
  const nameKey = (c: any) => compact(c[2]) + (/lv\.?\s*x/i.test(String(c[3])) && !/lvx$/.test(compact(c[2])) ? 'lvx' : '')

  // Work out an expansion for sets that have none, and replace one that hardly matches (the trainer kits
  // point at the wrong Cardmarket expansion) when another has nearly every card's name.
  const subset = new Set<number>()
  const coverage = (e: number, list: any[]) => list.filter(c => cmByExpCompact.has(e + '|' + compact(c[2]))).length
  for (const [si, list] of bySet) {
    const s = sets[si]
    if (s.cm && list.length >= 5 && coverage(s.cm, list) < list.length * 0.75) {
      const tally = new Map<number, number>()
      for (const c of list) for (const [e] of cmByExpCompactFor(compact(c[2]))) tally.set(e, (tally.get(e) || 0) + 1)
      const best = [...tally.entries()].sort((a, b) => b[1] - a[1])[0]
      if (best && best[0] !== s.cm && best[1] >= list.length * 0.9 && best[1] - coverage(s.cm, list) >= list.length * 0.25) {
        inferred.push(`${s.name}: expansion ${s.cm} -> ${best[0]} (${best[1]}/${list.length} names)`)
        for (const c of list) for (const v of c[6]) if (v[1] && cmExp.get(v[1]) === s.cm) { used.delete(v[1]); v[1] = 0 }
        s.cm = best[0]
      }
    }
    if (s.cm) continue
    // 1) the expansion most of its already-linked cards point to
    const linked = new Map<number, number>(); let nLinked = 0
    for (const c of list) for (const v of c[6]) if (isPlain(v[0]) && v[1] && cmExp.has(v[1])) { const e = cmExp.get(v[1])!; linked.set(e, (linked.get(e) || 0) + 1); nLinked++; break }
    const top = [...linked.entries()].sort((a, b) => b[1] - a[1])[0]
    if (top && top[1] >= 3 && top[1] >= nLinked * 0.6) {
      s.cm = top[0]; if (claimed.has(top[0])) subset.add(si); claimed.add(top[0])
      inferred.push(`${s.name} -> expansion ${top[0]} (from its linked cards)`); continue
    }
    const parentName = s.name.replace(/\s+(Trainer Gallery|Shiny Vault|Galarian Gallery)$/i, '').toLowerCase()
    const parent = parentName !== s.name.toLowerCase() ? byName.get(parentName) : undefined
    if (parent?.cm) { s.cm = parent.cm; subset.add(si); inferred.push(`${s.name} -> ${parent.name}`); continue }
    const tally = new Map<number, number>()
    for (const c of list) {
      const exps = new Set<number>()
      for (const [k] of cmByExpCompactFor(compact(c[2]))) exps.add(k)
      exps.forEach(e => tally.set(e, (tally.get(e) || 0) + 1))
    }
    const best = [...tally.entries()].filter(([e]) => !claimed.has(e)).sort((a, b) => b[1] - a[1])[0]
    if (best && best[1] >= Math.max(5, list.length * 0.6)) { s.cm = best[0]; claimed.add(best[0]); inferred.push(`${s.name} -> expansion ${best[0]} (${best[1]}/${list.length})`) }
  }

  // A card linked to a product in a different expansion, while its own set's expansion has a card of that
  // name, is pointing at the wrong product (Hidden Fates 9 Charizard-GX had the Shiny Vault one): unlink it.
  for (const [si, list] of bySet) {
    const s = sets[si]; if (!s.cm) continue
    for (const c of list) for (const v of c[6]) {
      if (!isPlain(v[0]) || !v[1]) continue
      const e = cmExp.get(v[1])
      if (e !== undefined && e !== s.cm && cmByExpCompact.has(s.cm + '|' + compact(c[2]))) { used.delete(v[1]); v[1] = 0; cmFixed++ }
    }
  }
  for (const c of cards) for (const v of c[6]) if (v[1]) used.add(v[1])

  // Main sets first, so subsets sharing their expansion get what's left over.
  const order = [...bySet.keys()].sort((a, b) => Number(subset.has(a)) - Number(subset.has(b)))
  for (const si of order) {
    const s = sets[si]
    if (!s.cm) continue
    const groups = new Map<string, any[]>()
    for (const c of bySet.get(si)!) if (missing(c)) { const k = nameKey(c); if (!groups.has(k)) groups.set(k, []); groups.get(k)!.push(c) }
    const assign = (c: any, id: number) => { for (const v of c[6]) if (fillable(c, v[0]) && !v[1]) v[1] = id; used.add(id); cmFilled++ }
    const extra: [string, any[]][] = []
    // First the clear cases: as many products as cards, matched in number order.
    for (const [name, list] of groups) {
      const cands = (cmByExpCompact.get(s.cm + '|' + name) || []).filter(id => !used.has(id)).sort((a, b) => a - b)
      list.sort((a, b) => localSort(a[1], b[1]))
      if (cands.length > list.length) { extra.push([name, list]); continue }
      list.forEach((c, i) => { if (cands[i]) assign(c, cands[i]) })
      // Kits repeat the same basic Energy many times; Cardmarket has it once, so they share it.
      if (/energy$/.test(name) && cands.length && cands.length < list.length)
        list.slice(cands.length).forEach(c => { for (const v of c[6]) if (fillable(c, v[0]) && !v[1]) v[1] = cands[0]; cmFilled++ })
    }
    // More products than cards (a stamped or promo version shares the name): take the one whose id sits
    // among the neighbouring cards' ids, since Cardmarket lists a set's cards together.
    if (extra.length) {
      const all = bySet.get(si)!.slice().sort((a, b) => localSort(a[1], b[1]))
      const plainCm = (c: any) => { const v = c?.[6]?.find((x: any) => isPlain(x[0]) && x[1]); return v ? v[1] as number : 0 }
      for (const [name, list] of extra) for (const c of list) {
        const cands = (cmByExpCompact.get(s.cm + '|' + name) || []).filter(id => !used.has(id))
        if (!cands.length) continue
        const i = all.indexOf(c); const near: number[] = []
        for (const j of [i - 3, i - 2, i - 1, i + 1, i + 2, i + 3]) { const n = plainCm(all[j]); if (n) near.push(n) }
        const d = (id: number) => near.length ? Math.min(...near.map(n => Math.abs(n - id))) : id
        assign(c, cands.reduce((a, b) => d(a) <= d(b) ? a : b))
      }
    }
  }
}
/**
 * A main set and its Shiny Vault / Trainer Gallery share one Cardmarket expansion, and the card database
 * sometimes gives the main card the vault card's product (Hidden Fates 9 Charizard-GX got SV49's £365 price).
 * Each set's cards sit in their own run of product ids, so when two same-name cards would each sit closer to
 * the other set's run, swap them.
 */
let cmSwapped = 0
function fixSubsetSwaps() {
  const isPlain = (k: string) => !k.includes('+') && !k.includes('~')
  const plainCm = (c: any) => { const v = c?.[6]?.find((x: any) => isPlain(x[0]) && x[1]); return v ? v[1] as number : 0 }
  const byExp = new Map<number, number[]>()
  sets.forEach((s, i) => { if (s.lang === 'EN' && s.cm) { if (!byExp.has(s.cm)) byExp.set(s.cm, []); byExp.get(s.cm)!.push(i) } })
  const bySet = new Map<number, any[]>()
  for (const c of cards) { if (!bySet.has(c[0])) bySet.set(c[0], []); bySet.get(c[0])!.push(c) }
  for (const list of bySet.values()) list.sort((a, b) => localSort(a[1], b[1]))
  const near = (si: number, c: any) => {
    const l = bySet.get(si)!; const i = l.indexOf(c); const out: number[] = []
    for (const j of [i - 2, i - 1, i + 1, i + 2]) { const n = plainCm(l[j]); if (n) out.push(n) }
    return out
  }
  const dist = (id: number, ns: number[]) => ns.length ? Math.min(...ns.map(n => Math.abs(n - id))) : 1e9
  for (const group of byExp.values()) {
    if (group.length < 2) continue
    for (let x = 0; x < group.length; x++) for (let y = x + 1; y < group.length; y++) {
      const A = group[x], B = group[y]
      const bNames = new Map<string, any[]>()
      for (const c of bySet.get(B)!) { const k = compact(c[2]); if (!bNames.has(k)) bNames.set(k, []); bNames.get(k)!.push(c) }
      for (const a of bySet.get(A)!) for (const b of bNames.get(compact(a[2])) || []) {
        const ia = plainCm(a), ib = plainCm(b); if (!ia || !ib || ia === ib) continue
        const nA = near(A, a), nB = near(B, b)
        const now = dist(ia, nA) + dist(ib, nB), swapped = dist(ib, nA) + dist(ia, nB)
        // Swap when both fit the other set's run better, or when one card's product is miles from its own
        // set's run and its namesake's product sits right in it.
        const better = swapped < now && dist(ib, nA) <= 30 && dist(ia, nB) <= 30
        const outlierA = dist(ia, nA) > 1000 && dist(ib, nA) <= 100
        const outlierB = dist(ib, nB) > 1000 && dist(ia, nB) <= 100
        if (better || outlierA || outlierB) {
          for (const v of a[6]) if (isPlain(v[0]) && v[1] === ia) v[1] = ib
          for (const v of b[6]) if (isPlain(v[0]) && v[1] === ib) v[1] = ia
          cmSwapped++
        }
      }
    }
  }
}
const expsByCompact = new Map<string, Set<number>>()
for (const k of cmByExpCompact.keys()) {
  const i = k.indexOf('|'); const e = Number(k.slice(0, i)), n = k.slice(i + 1)
  if (!expsByCompact.has(n)) expsByCompact.set(n, new Set())
  expsByCompact.get(n)!.add(e)
}
function cmByExpCompactFor(n: string): [number][] { return [...(expsByCompact.get(n) || [])].map(e => [e]) }
fillMissing()
fixSubsetSwaps()
console.log(`Main/subset cards swapped to the right product: ${cmSwapped}`)

// Versions the card database leaves out (cosmos holos from blisters, battle deck reverses...).
{
  const extra = JSON.parse(fs.readFileSync(new URL('../data/extra-versions.json', import.meta.url), 'utf8'))
  let n = 0
  for (const c of cards) for (const [k, cm] of extra[sets[c[0]].k]?.[c[1]] || []) if (!c[6].some((v: any) => v[0] === k)) { c[6].push([k, cm]); n++ }
  // The database gives these reprints no rarity at all.
  for (const c of cards) if (sets[c[0]].k === 'EN:30th-c' && (!c[3] || c[3] === 'None')) c[3] = 'Classic Collection'
  console.log(`Extra versions added: ${n}`)
}

/**
 * Promos and energies are missing from both picture sources above, but the second source's image host has them under
 * "<set>-<number>". Ask for each one and keep only links that really return a picture (not a "no image" stand-in).
 */
const picStats: any = { tried: 0, found: 0, missing: [] as string[] }
{
  const HOST: Record<string, string> = { mep: 'mep', svp: 'svp', swshp: 'swshp', mee: 'mee', sve: 'sve' }
  const base = 'https://images.scrydex.com/pokemon/'
  const look = async (url: string): Promise<{ status: number, type: string, size: number, hash: string }> => {
    for (let i = 0; ; i++) {
      try {
        const r = await fetch(url, { signal: AbortSignal.timeout(20000) })
        const b = Buffer.from(await r.arrayBuffer())
        if (r.status >= 500 || r.status === 429) throw new Error('status ' + r.status)
        return { status: r.status, type: r.headers.get('content-type') || '', size: b.length, hash: createHash('sha1').update(b).digest('hex') }
      } catch (e) {
        if (i >= 3) return { status: 0, type: String(e), size: 0, hash: '' }
        await new Promise(ok => setTimeout(ok, 1500 * (i + 1)))
      }
    }
  }
  const blank = await look(base + 'mep-9999/small')
  picStats.blank = [blank.status, blank.type, blank.size]
  const todo = cards.filter(c => c[8] === 0 && sets[c[0]].lang === 'EN' && HOST[sets[c[0]].id])
  const seen = new Map<string, string>()
  let next = 0
  const worker = async () => {
    while (next < todo.length) {
      const c = todo[next++]
      const id = HOST[sets[c[0]].id] + '-' + String(c[1]).replace(/^0+(?=\d)/, '')
      picStats.tried++
      const r = await look(`${base}${id}/small`)
      const ok = r.status === 200 && r.type.startsWith('image/') && r.size > 4000 && r.hash !== blank.hash && !seen.has(r.hash)
      if (r.hash) seen.set(r.hash, id)
      if (ok) { c[8] = [`${base}${id}/small`, `${base}${id}/large`]; picStats.found++ }
      else picStats.missing.push(`${id} ${c[2]} (${r.status} ${r.size})`)
    }
  }
  await Promise.all(Array.from({ length: 6 }, worker))
  const own = JSON.parse(fs.readFileSync(new URL('../data/extra-pictures.json', import.meta.url), 'utf8'))
  picStats.own = []
  for (const c of cards) {
    const pics = own[sets[c[0]].k + ':' + c[1]]; if (!pics) continue
    const r = await look(pics[0])
    const ok = r.status === 200 && r.type.startsWith('image/') && r.size > 4000 && r.hash !== blank.hash
    if (ok) c[8] = pics
    picStats.own.push(`${c[1]} ${c[2]}: ${r.status} ${r.type.slice(0, 60)} ${r.size}`)
  }
  console.log('Promo pictures:', JSON.stringify(picStats))
}

// Report of cards still without a Cardmarket link, with what Cardmarket has left in that expansion.
{
  const used = new Set<number>(); for (const c of cards) for (const v of c[6]) if (v[1]) used.add(v[1])
  const leftByExp = new Map<number, string[]>()
  for (const [id, e] of cmExp) if (!used.has(id)) { if (!leftByExp.has(e)) leftByExp.set(e, []); leftByExp.get(e)!.push(id + ' ' + cmNames.get(id)) }
  const rep: any[] = []
  sets.forEach((s, si) => {
    if (s.lang !== 'EN') return
    const miss = cards.filter(c => c[0] === si && !c[6].some((v: any) => v[1])).map(c => c[1] + ' ' + c[2])
    if (!miss.length) return
    const tally = new Map<number, number>()
    for (const c of cards) if (c[0] === si) for (const e of expsByCompact.get(compact(c[2])) || []) tally.set(e, (tally.get(e) || 0) + 1)
    rep.push({ set: s.name, id: s.id, cm: s.cm, n: cards.filter(c => c[0] === si).length, miss, left: s.cm ? (leftByExp.get(s.cm) || []).slice(0, 60) : [],
      topExp: [...tally.entries()].sort((a, b) => b[1] - a[1]).slice(0, 4).map(([e, n]) => [e, n, (leftByExp.get(e) || []).slice(0, 5)]) })
  })
  fs.writeFileSync('/tmp/cm-report.json', JSON.stringify(rep))
}
console.log(`Cardmarket links filled in: ${cmFilled}; sets given an expansion: ${inferred.length}`)
console.log(inferred.join('\n'))

console.log(`Cardmarket links checked: ${cmChecked}, corrected: ${cmFixed}`)
// ---------- CardCorpus: Simplified Chinese sets, and pictures the other sources don't have ----------
// Data: CardCorpus (https://github.com/cardcorpus/pokemon-card-dataset), CC BY 4.0. Pictures are linked, not copied.
// A picture is stored as "c:<id>"; the app turns it into an address on img.cardcorpus.com.
const ccStats: any = { zhSets: 0, zhCards: 0, zhLinked: 0, jaPics: 0, enPics: 0, jaMissing: {} as Record<string, number> }
const ccDir = process.env.CARDCORPUS_DIR || ''
if (ccDir && fs.existsSync(path.join(ccDir, 'v1', 'sets'))) {
  const readAll = (catalog: string) => {
    const dir = path.join(ccDir, 'v1', 'sets', catalog)
    return fs.existsSync(dir) ? fs.readdirSync(dir).filter(f => f.endsWith('.json')).sort().map(f => ({ file: f, d: JSON.parse(fs.readFileSync(path.join(dir, f), 'utf8')) })) : []
  }
  const short = (c: any) => String(c.number?.short || c.id)
  const num = (x: string) => numKey(String(x).split('/')[0])
  const pic = (c: any) => c.picture?.front?.image ? 'c:' + c.picture.front.image : 0

  // --- pictures for Japanese (and the odd English) cards ---
  const JA_ALIAS: Record<string, string> = {
    VS1: 'pokemon-vs', web1: 'pokemon-web', E1: 'expedition-expansion', E2: 'the-town-on-no-map', E3: 'wind-from-the-sea', E4: 'split-earth', E5: 'mysterious-mountains',
    neo1: 'gold-silver-to-a-new-world-neo-genesis', neo2: 'crossing-the-ruins-neo-discovery', neo3: 'awakening-legends-neo-revelation', neo4: 'darkness-and-to-light-neo-destiny',
    PMCG1: 'expansion-pack-base-set', PMCG2: 'pokemon-jungle', PMCG3: 'mystery-of-the-fossils', PMCG4: 'rocket-gang', PMCG5: 'leader-s-stadium-gym-heroes', PMCG6: 'challenge-from-the-darkness-gym-challenge',
    ADV1: 'adv-expansion-pack', PCG1: 'flight-of-legends', PCG2: 'clash-of-the-blue-sky', PCG3: 'rocket-gang-strikes-back', PCG4: 'golden-sky-silvery-ocean', PCG5: 'mirage-forest',
    PCG6: 'holon-research-tower', PCG7: 'holon-phantom', PCG8: 'miracle-crystal', PCG9: 'offense-and-defense-of-the-furthest-ends', BW8a: 'spiral-force',
    SM1p: 'enhanced-expansion-pack-sun-moon', SM2p: 'facing-a-new-trial', SM3p: 'shining-legends', SM4p: 'gx-battle-boost', SM5p: 'ultra-force',
  }
  const same = (n: string) => n.normalize('NFKC').toLowerCase().replace(/[\s・･'’.\-]/g, '')
  const fillPics = (lang: string, catalog: string) => {
    const all = readAll(catalog)
    const byCode = new Map<string, any[]>(), byId = new Map<string, any>(), byName = new Map<string, any[]>()
    const put = (m: Map<string, any[]>, k: string, v: any) => { if (!k) return; if (!m.has(k)) m.set(k, []); m.get(k)!.push(v) }
    for (const { file, d } of all) { byId.set(file.replace('.json', ''), d); put(byCode, String(d.code || '').toUpperCase(), d); put(byName, norm(d.englishName || d.name || ''), d) }
    sets.forEach((s, si) => {
      if (s.lang !== lang) return
      const want = cards.filter(c => c[0] === si && c[8] === 0)
      if (!want.length) return
      const from = lang === 'JA' ? (JA_ALIAS[s.id] ? [byId.get(JA_ALIAS[s.id])].filter(Boolean) : byCode.get(s.id.toUpperCase()) || []) : byName.get(norm(s.name)) || []
      const pool = from.flatMap((d: any) => d.cards).filter((h: any) => h.picture?.front?.image)
      if (!pool.length) { if (lang === 'JA') ccStats.jaMissing[s.id] = want.length; return }
      const agrees = (c: any, h: any) => (c[4] > 0 && h.species?.some((x: any) => x.id === c[4])) || [h.name, h.englishName].some(n => n && [c[2], c[7]].some(m => m && same(m) === same(n)))
      const used = new Set<any>()
      const take = (c: any, h: any) => { c[8] = pic(h); used.add(h); if (lang === 'JA') ccStats.jaPics++; else ccStats.enPics++ }
      // Same number, and the Pokémon or the name agrees too.
      for (const c of want) { const h = pool.find((h: any) => num(short(h)) === num(c[1]) && agrees(c, h)); if (h) take(c, h) }
      // Old Japanese sets have no numbers on the cards, so the sources count differently: go by name, in order.
      for (const c of want) if (c[8] === 0) {
        const named = pool.filter((h: any) => !used.has(h) && [h.name, h.englishName].some(n => n && [c[2], c[7]].some(m => m && same(m) === same(n))))
        if (named.length) take(c, named[0])
      }
      // Same number in a set numbered the same way throughout, where only the spelling of the name differs.
      const matched = want.filter(c => c[8] !== 0).length
      if (matched >= want.length * 0.8) for (const c of want) if (c[8] === 0) { const h = pool.find((h: any) => !used.has(h) && num(short(h)) === num(c[1])); if (h) take(c, h) }
      const left = want.filter(c => c[8] === 0).length
      if (left && lang === 'JA') ccStats.jaMissing[s.id] = left
    })
  }
  fillPics('JA', 'japanese')
  fillPics('EN', 'english')

  // --- Simplified Chinese sets ---
  const FINISH: Record<string, string> = {
    non_holo: 'normal', holo: 'holo', reverse_holo: 'reverse', master_ball: 'reverse-masterball', poke_ball: 'reverse-pokeball', energy_symbol: 'reverse-energy',
    stars: 'holo-stars', rotary: 'holo-rotary', mirror_holo: 'holo-mirror', glitter_holo: 'holo-glitter', cracked_ice_holo: 'holo-cracked-ice',
  }
  const slug = (x: string) => x.toLowerCase().replace(/_stamp$/, '').replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '')
  const img = (id?: string) => id ? `https://img.cardcorpus.com/s1/240/${id}.avif` : ''
  const taken = new Set<string>()
  for (const { file, d } of readAll('zh-hans')) {
    const mf = path.join(ccDir, 'v1', 'marketplaces', 'zh-hans', file)
    const market = fs.existsSync(mf) ? JSON.parse(fs.readFileSync(mf, 'utf8')).cards || {} : {}
    let code = String(d.code || (d.type === 'energy' ? 'SVEC' : slug(file.replace('.json', ''))))
    if (taken.has(code)) code += '-' + slug(file.replace('.json', ''))
    taken.add(code)
    const printed = Number(d.printedTotal) || 0
    const era = d.era?.englishName || 'Other'
    const si = sets.length
    sets.push({
      k: 'ZH:' + code, lang: 'ZH', id: code, name: d.englishName || d.name, nameEn: d.englishName || '',
      series: era + (['deck', 'box', 'prize', 'energy'].includes(d.type) ? ' · decks & boxes' : ''), serieId: '', date: String(d.released?.date || ''),
      // Gem Packs print "/07" (versions per Pokémon), which isn't the size of the set.
      total: printed < 20 && d.cards.length > printed * 3 ? 0 : printed,
      abbr: code, cm: 0, logo: img(d.logo), symbol: img(d.symbol),
    })
    const seen = new Set<string>()
    for (const c of d.cards) {
      let id = short(c).replace(/[|:]/g, '-'); if (seen.has(id)) id = String(c.id).replace(/[|:]/g, '-'); if (seen.has(id)) continue
      seen.add(id)
      const vs: [string, number][] = []
      for (const v of c.variants || []) {
        let k = FINISH[v.finish] || (v.finish ? 'holo-' + slug(v.finish) : 'normal')
        if (v.stamp) k += '+' + slug(String(v.stamp))
        if (v.size && v.size !== 'standard') k += '~' + slug(String(v.size))
        if (vs.some(x => x[0] === k)) k += (k.includes('+') ? '-' : '+') + slug(String(v.id))
        if (vs.some(x => x[0] === k)) continue
        const cm = Number(market[c.id]?.variants?.[v.id]?.cardmarket?.product) || 0
        if (cm) ccStats.zhLinked++
        vs.push([k, cm])
      }
      if (!vs.length) vs.push(['normal', 0])
      const rarity = String(c.rarity || '').replace(/\s*\([^)]*\)$/, '')
      cards.push([si, id, c.englishName || c.name, rarity, Number(c.species?.[0]?.id) || 0, String(c.cardType || '').slice(0, 1).toUpperCase(), vs, c.name && c.name !== c.englishName ? c.name : '', pic(c)])
      ccStats.zhCards++
    }
    ccStats.zhSets++
  }
  console.log('CardCorpus:', JSON.stringify(ccStats))
}

const out = { v: 1, built: new Date().toISOString(), stats: { cmChecked, cmFixed, cmFilled, cmSwapped, inferred: inferred.length, cmProducts: cmNames.size, pics: picStats, cc: ccStats }, sets, cards }
fs.writeFileSync(outFile, JSON.stringify(out))
console.log(`Japanese cards named from Cardmarket: ${jaNamed}`)
const sample = cards.filter(c => sets[c[0]].lang === 'JA' && c[7]).slice(0, 8).map(c => c[2] + ' / ' + c[7])
console.log('sample:', sample.join(' | '))
const pics = cards.filter(c => c[8] === 1).length, alt = cards.filter(c => Array.isArray(c[8])).length
console.log(`pictures: ${pics} TCGdex, ${alt} pokemontcg.io, ${cards.length - pics - alt} none`)
console.log(`${sets.length} sets, ${cards.length} cards (${sets.filter(s => s.lang === 'EN').length} EN sets, ${sets.filter(s => s.lang === 'JA').length} JA sets)`)
