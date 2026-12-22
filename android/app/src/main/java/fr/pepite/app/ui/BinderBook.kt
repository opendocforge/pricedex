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

    /** « 16 % » ; jamais « 0 % » pour un classeur commencé ni « 100 % » avant la dernière carte. */
    val percent: Int
        get() = when {
            owned == 0 -> 0
            missing == 0 -> 100
            else -> Math.round(progress * 100).coerceIn(1, 99)
        }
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

/** « Évolutions à Paldea » → « Évolutions » : le nom qui tient sur un dos ou un intercalaire. */
internal fun shortSetName(name: String, max: Int = 11): String {
    val cut = NameBreaks.map { name.indexOf(it) }.filter { it >= 4 }.minOrNull()
    val head = if (cut != null) name.substring(0, cut) else name
    if (head.length <= max) return head
    val word = head.substringBefore(' ')
    return if (word.length >= 4) word else head
}
