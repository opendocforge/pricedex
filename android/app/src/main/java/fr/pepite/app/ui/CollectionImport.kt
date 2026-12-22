package fr.pepite.app.ui

import uniffi.pricedex_ffi.FfiImportItem
import uniffi.pricedex_ffi.FfiImportMatch
import uniffi.pricedex_ffi.FfiImportRow

internal enum class ImportStage { READY, CHECK, MISSING }

/**
 * Relecture d'un fichier avant import. Une ligne sûre est retenue d'office, sauf si le même exemplaire
 * est déjà dans la collection ; une ligne incertaine attend que l'utilisateur désigne sa carte.
 */
internal data class ImportReview(
    val rows: List<FfiImportRow>,
    val kept: Set<Int> = rows.indices.filterTo(mutableSetOf()) {
        rows[it].quality == FfiImportMatch.SURE && rows[it].item?.alreadyOwned == false
    }
) {
    private val byStage = rows.indices.groupBy { stageOf(rows[it]) }

    val cardCount: Int = kept.sumOf { rows[it].quantity.toInt() }

    fun lines(stage: ImportStage): List<Int> = byStage[stage].orEmpty()

    fun toggle(index: Int): ImportReview = copy(kept = if (index in kept) kept - index else kept + index)

    /** L'utilisateur a désigné sa carte : la ligne devient sûre. */
    fun choose(index: Int, item: FfiImportItem): ImportReview = copy(
        rows = rows.toMutableList().also {
            it[index] = it[index].copy(item = item, quality = FfiImportMatch.SURE, alternatives = emptyList())
        },
        kept = kept + index
    )

    /** Garde la première carte proposée pour toutes les lignes encore à vérifier. */
    fun acceptAll(): ImportReview {
        val waiting = lines(ImportStage.CHECK)
        val accepted = rows.toMutableList()
        waiting.forEach { accepted[it] = accepted[it].copy(quality = FfiImportMatch.SURE, alternatives = emptyList()) }
        return copy(rows = accepted, kept = kept + waiting)
    }

    fun keptRows(): List<FfiImportRow> = kept.sorted().map(rows::get)

    private companion object {
        fun stageOf(row: FfiImportRow): ImportStage = when {
            row.item == null -> ImportStage.MISSING
            row.quality == FfiImportMatch.CHECK -> ImportStage.CHECK
            else -> ImportStage.READY
        }
    }
}

/** Cartes à proposer pour une ligne incertaine, la plus probable d'abord. */
internal fun FfiImportRow.candidates(): List<FfiImportItem> = listOfNotNull(item) + alternatives
