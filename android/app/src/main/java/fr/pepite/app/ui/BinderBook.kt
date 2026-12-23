package fr.pepite.app.ui

import androidx.compose.runtime.Immutable
import fr.pepite.app.ui.theme.DividerColor
import fr.pepite.app.ui.theme.DividerColors
import uniffi.pricedex_ffi.FfiBinderSlot
import uniffi.pricedex_ffi.FfiCardSet

// Style « Classeur » : une extension devient un classeur de pages de neuf cases.

internal const val POCKETS_PER_PAGE = 9

/** Classeur d'une extension commencée, avec la couleur de son intercalaire. */
@Immutable
internal data class SetBinder(
    val set: FfiCardSet,
    val owned: Int,
    val color: DividerColor,
    /** Valeur des cartes brutes possédées, dans la devise affichée. */
    val valueCents: Long,
    /** Les plus chères d'abord. */
    val topItems: List<OwnedItem>
) {
    val total: Int get() = set.totalCards.toInt().coerceAtLeast(owned)
    val progress: Float get() = if (total == 0) 0f else owned.toFloat() / total
    val missing: Int get() = total - owned

    val percent: Int get() = completionPercent(owned, total)
}

/** « 16 % » ; jamais « 0 % » pour une extension commencée ni « 100 % » avant la dernière carte. */
internal fun completionPercent(owned: Int, total: Int): Int = when {
    owned == 0 || total == 0 -> 0
    owned >= total -> 100
    else -> Math.round(owned * 100f / total).coerceIn(1, 99)
}

/** Extension épinglée depuis sa page : raccourci de l'accueil et widget « Extension suivie ». */
internal const val PINNED_SET_KEY = "pinned_set_id"

/** Avancement de l'extension montrée par le widget. */
@Immutable
internal data class FollowedSet(val id: String, val name: String, val owned: Int, val total: Int) {
    val missing: Int get() = total - owned
    val percent: Int get() = completionPercent(owned, total)
}

/** L'extension épinglée ; à défaut, la plus avancée de celles qui restent à finir. */
internal fun followedSet(pinnedId: String?, sets: List<FfiCardSet>, ownedBySet: Map<String, Int>): FollowedSet? {
    fun of(set: FfiCardSet): FollowedSet {
        val owned = ownedBySet[set.id] ?: 0
        return FollowedSet(set.id, set.name, owned, set.totalCards.toInt().coerceAtLeast(owned))
    }
    sets.firstOrNull { it.id == pinnedId }?.let { return of(it) }
    val started = sets.filter { (ownedBySet[it.id] ?: 0) > 0 }.map(::of)
    val order = compareBy<FollowedSet>({ it.owned.toDouble() / it.total }, { it.owned })
    return started.filter { it.missing > 0 }.maxWithOrNull(order) ?: started.maxWithOrNull(order)
}

/**
 * Un classeur par extension commencée, le plus avancé d'abord. La couleur suit l'ordre d'arrivée
 * dans la collection : compléter une page ne change pas la couleur des autres classeurs. Seule
 * exception, deux des premiers classeurs (côte à côte à l'écran) n'ont jamais la même.
 */
internal fun setBinders(items: List<OwnedItem>, sets: List<FfiCardSet>, ownedBySet: Map<String, Int>): List<SetBinder> {
    val bySet = items.filter { it.isCard && it.setId != null }.groupBy { it.setId!! }
    val firstSeen = bySet.mapValues { (_, cards) -> cards.minOf { it.entry.addedAtUnix } }
    val colorRank = firstSeen.entries.sortedWith(compareBy({ it.value }, { it.key })).withIndex().associate { it.value.key to it.index }
    val binders = sets.mapNotNull { set ->
        val cards = bySet[set.id] ?: return@mapNotNull null
        val owned = ownedBySet[set.id] ?: 0
        if (owned == 0) return@mapNotNull null
        val raw = cards.filter { !it.isGraded }
        SetBinder(
            set = set,
            owned = owned,
            color = DividerColors[(colorRank[set.id] ?: 0) % DividerColors.size],
            valueCents = raw.sumOf { it.entry.totalMarketValueCents },
            topItems = raw.sortedByDescending { it.entry.totalMarketValueCents }
        )
    }.sortedWith(compareByDescending<SetBinder> { it.progress }.thenByDescending { it.owned })
    val taken = mutableSetOf<DividerColor>()
    return binders.mapIndexed { i, binder ->
        if (i >= DividerColors.size || taken.add(binder.color)) return@mapIndexed binder
        val free = DividerColors.first { it !in taken }
        taken += free
        binder.copy(color = free)
    }
}

/** Pages d'un classeur : les cartes dans l'ordre des numéros, neuf par page. */
@Immutable
internal class BinderPages(val slots: List<FfiBinderSlot>) {
    val count: Int = (slots.size + POCKETS_PER_PAGE - 1) / POCKETS_PER_PAGE

    fun page(index: Int): List<FfiBinderSlot> = slots.drop(index * POCKETS_PER_PAGE).take(POCKETS_PER_PAGE)

    /** La page la mieux remplie : celle qu'on a envie de voir en ouvrant. */
    fun fullest(): Int = (0 until count).maxByOrNull { p -> page(p).count { it.ownedQuantity > 0u } } ?: 0

    /** Page et case (à partir de 0) d'une carte, ou null si elle n'est pas dans ce classeur. */
    fun locate(cardId: String): Pair<Int, Int>? {
        val i = slots.indexOfFirst { it.cardId == cardId }
        return if (i < 0) null else i / POCKETS_PER_PAGE to i % POCKETS_PER_PAGE
    }

    /** Ce qu'il manque à une page : nombre de cartes, somme des cotes connues, cotes inconnues. */
    fun missing(index: Int): MissingCards {
        val empty = page(index).filter { it.ownedQuantity == 0u }
        return MissingCards(
            cards = empty.size,
            cents = empty.sumOf { it.marketPriceEurCents ?: 0L },
            unpriced = empty.count { (it.marketPriceEurCents ?: 0L) <= 0L }
        )
    }
}

internal data class MissingCards(val cards: Int, val cents: Long, val unpriced: Int)

private val NameBreaks = listOf(" à ", " de ", " du ", " des ", " et ", " of ", " and ", " & ", " : ", ": ", " – ", " - ", " (")

/**
 * « Évolutions à Paldea » → « Évolutions », « Collection McDonald's 2021 » → « McDonald's 2021 » : le
 * nom qui tient sur un dos ou un intercalaire.
 */
internal fun shortSetName(name: String, max: Int = 11): String {
    val own = name.removePrefix("Collection ")
    if (own.length <= max) return own
    val cut = NameBreaks.map { own.indexOf(it) }.filter { it >= 4 }.minOrNull()
    val head = if (cut != null) own.substring(0, cut) else own
    if (head.length <= max) return head
    // Autant de mots entiers que possible.
    val words = head.substring(0, max + 1).substringBeforeLast(' ', "")
    return if (words.length >= 4) words else head
}

/** « #4/102 », ou null pour les cartes sans numéro (énergies, anciennes cartes japonaises). */
internal fun numberTag(number: String): String? = number.takeIf { it.isNotBlank() }?.let { "#$it" }

/** « Smogo (4/102) », ou le nom seul. */
internal fun nameWithNumber(name: String, number: String): String = if (number.isBlank()) name else "$name ($number)"
