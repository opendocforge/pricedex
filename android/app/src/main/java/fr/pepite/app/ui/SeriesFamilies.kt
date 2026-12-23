package fr.pepite.app.ui

import fr.pepite.app.R
import uniffi.pricedex_ffi.FfiCardSet

/**
 * Grandes sections de la Collection : séries principales, spéciales, pays d'Asie, autres jeux. `country` ouvre
 * le nom des séries du pays dans le catalogue (« Japon · Scarlet & Violet »).
 */
internal enum class FamilySection(val titleRes: Int, val country: String? = null) {
    MAIN(R.string.family_section_main),
    SPECIAL(R.string.family_section_special),
    JAPAN(R.string.family_section_japan, "Japon"),
    KOREA(R.string.family_section_korea, "Corée"),
    TAIWAN(R.string.family_section_taiwan, "Taïwan"),
    CHINA(R.string.family_section_china, "Chine"),
    OTHER(R.string.family_section_other)
}

/** Une famille d'extensions (XY, McDonald's, Wizards…) : ce qu'on ouvre d'un tap dans la Collection. */
internal data class SeriesFamily(val name: String, val section: FamilySection)

internal data class FamilyGroup(val family: SeriesFamily, val sets: List<FfiCardSet>)

/**
 * Range une série du catalogue dans sa famille. Les petites séries d'une même époque sont réunies
 * (Base, Gym, Neo… sous « Wizards of the Coast »), les produits à part vont dans les spéciales
 * (McDonald's, kits du dresseur, POP, promos, Pocket) et les séries d'un pays d'Asie dans sa section.
 */
internal fun seriesFamily(series: String, setId: String, otherLabel: String): SeriesFamily {
    val s = series.trim()
    FamilySection.entries.firstOrNull { it.country != null && s.startsWith(it.country) }?.let { section ->
        val name = s.removePrefix(section.country.orEmpty()).trimStart(' ', '·').trim()
        return SeriesFamily(name.ifBlank { s }, section)
    }
    if (!setId.startsWith("pkmn")) return SeriesFamily(s.ifBlank { otherLabel }, FamilySection.OTHER)
    return when (s) {
        "Base", "Gym (Wizards)", "Neo", "Legendary Collection", "Wizards of the Coast" ->
            SeriesFamily("Wizards of the Coast", FamilySection.MAIN)
        "e-cards" -> SeriesFamily("e-Card", FamilySection.MAIN)
        "HeartGold SoulSilver", "L'appel des Légendes" -> SeriesFamily("HeartGold SoulSilver", FamilySection.MAIN)
        "Collection McDonald's" -> SeriesFamily("McDonald's", FamilySection.SPECIAL)
        "Kits du dresseur" -> SeriesFamily("Kits du dresseur", FamilySection.SPECIAL)
        "POP" -> SeriesFamily("POP Series", FamilySection.SPECIAL)
        "Promos & Spéciales", "Promos & Spéciaux" -> SeriesFamily("Promos", FamilySection.SPECIAL)
        "Jeu de Cartes à Collectionner Pokémon Pocket" -> SeriesFamily("Pokémon Pocket", FamilySection.SPECIAL)
        "" -> SeriesFamily(otherLabel, FamilySection.SPECIAL)
        else -> SeriesFamily(s, FamilySection.MAIN)
    }
}

/**
 * Regroupe les extensions par famille : sections dans l'ordre, puis familles de la plus récente
 * à la plus ancienne (date médiane, pour qu'une famille de promos étalée sur 20 ans ne passe pas
 * devant l'époque en cours). Dans une famille, extensions de la plus récente à la plus ancienne.
 */
internal fun groupSetsByFamily(sets: List<FfiCardSet>, otherLabel: String): List<FamilyGroup> =
    sets.groupBy { seriesFamily(it.series, it.id, otherLabel) }
        .map { (family, list) -> FamilyGroup(family, list.sortedByDescending { it.releaseDate.orEmpty() }) }
        .sortedWith(
            compareBy<FamilyGroup> { it.family.section.ordinal }
                .thenByDescending { g -> g.sets.mapNotNull { it.releaseDate }.sorted().let { d -> d.getOrNull(d.size / 2) }.orEmpty() }
        )

/**
 * Date de sortie à montrer. Des extensions coréennes, on ne connaît que l'année ; des chinoises, seulement
 * l'arrivée dans la liste Cardmarket, qui ne sert qu'à les ranger.
 */
internal fun releaseLabel(set: FfiCardSet): String? = when (singleLanguage(set.id)) {
    "KR" -> set.releaseDate?.take(4)
    "ZH" -> null
    else -> formatReleaseMonth(set.releaseDate)
}

/** Années couvertes par une famille, « 2013–2016 » ou « 2024 ». */
internal fun familyYears(sets: List<FfiCardSet>): String? {
    val years = sets.filter { singleLanguage(it.id) != "ZH" }.mapNotNull { it.releaseDate?.take(4)?.toIntOrNull() }
    if (years.isEmpty()) return null
    val min = years.min()
    val max = years.max()
    return if (min == max) "$min" else "$min–$max"
}
