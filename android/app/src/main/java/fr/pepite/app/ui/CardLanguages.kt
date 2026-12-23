package fr.pepite.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette
import java.util.Locale
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCardSet
import uniffi.pricedex_ffi.FfiPrintedCard

// Les langues d'une carte : lesquelles proposer, leur drapeau, leur nom.

/** Langues proposées pour une carte occidentale ou un scellé, dans l'ordre des choix. */
internal val CARD_LANGUAGES = listOf("FR", "EN", "DE", "IT", "ES", "PT", "JP")

/** Extensions d'une seule langue, reconnues au début de leur identifiant. */
private val SINGLE_LANGUAGES = listOf("pkmn-jp-" to "JP", "pkmn-kr-" to "KR", "pkmn-tw-" to "TW", "pkmn-cn-" to "ZH")

/** Langue d'une carte, d'une extension ou d'un scellé d'Asie ; `null` ailleurs, où une fiche vaut pour plusieurs langues. */
internal fun singleLanguage(id: String): String? = SINGLE_LANGUAGES.firstOrNull { id.startsWith(it.first) }?.second

/** Langues à proposer pour un exemplaire de [id], avec celle déjà choisie. */
internal fun copyLanguages(id: String, chosen: String): List<String> =
    (singleLanguage(id)?.let { listOf(it) } ?: CARD_LANGUAGES).let { if (chosen in it) it else it + chosen }

/**
 * Parmi les autres versions d'une carte, une par langue d'Asie. Une carte occidentale garde « JP » dans ses
 * propres choix : seules les cartes d'une seule langue passent d'une fiche à l'autre pour le japonais.
 */
internal fun asianTwins(id: String, versions: List<FfiCard>): List<FfiCard> = versions
    .filter { version ->
        val language = singleLanguage(version.id)
        language != null && (language != "JP" || singleLanguage(id) != null)
    }
    .distinctBy { singleLanguage(it.id) }

/** Filtres du catalogue, code et libellé. Les langues ajoutées à la demande n'ont le leur qu'une fois là. */
internal fun catalogFilters(sets: List<FfiCardSet>): List<Pair<String, String>> {
    fun added(prefix: String) = sets.any { it.id.startsWith(prefix) }
    return listOfNotNull(
        "pokemon" to "Pokémon",
        "pokemon_jp" to "Pokémon JP",
        ("pokemon_kr" to "Pokémon KR").takeIf { added("pkmn-kr-") },
        ("pokemon_tw" to "Pokémon TW").takeIf { added("pkmn-tw-") },
        ("pokemon_cn" to "Pokémon CN").takeIf { added("pkmn-cn-") },
        "one_piece" to "One Piece",
        "lorcana" to "Lorcana"
    )
}

/** Drapeau d'une langue de carte ou de produit. */
internal fun languageFlag(code: String): String = when (code.uppercase()) {
    "FR" -> "🇫🇷"
    "EN" -> "🇬🇧"
    "DE" -> "🇩🇪"
    "IT" -> "🇮🇹"
    "ES" -> "🇪🇸"
    "PT" -> "🇧🇷"
    "JP", "JA" -> "🇯🇵"
    "KR" -> "🇰🇷"
    "TW" -> "🇹🇼"
    "ZH" -> "🇨🇳"
    else -> code.uppercase()
}

/** Nom d'une langue dans celle de l'app : « portugais (Brésil) ». */
internal fun languageName(code: String): String {
    val tag = when (code.uppercase()) {
        "PT" -> "pt-BR"
        "JP" -> "ja"
        "KR" -> "ko"
        "TW" -> "zh-Hant"
        "ZH" -> "zh-Hans"
        else -> code
    }
    return Locale.forLanguageTag(tag).getDisplayName(Locale.getDefault())
}

/** Choix d'une langue, sur autant de lignes qu'il en faut. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LanguageChoices(codes: List<String>, selected: String, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    FlowRow(
        modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        codes.forEach { code ->
            Choice("${languageFlag(code)} $code", selected == code, description = languageName(code)) { onSelect(code) }
        }
    }
}

/** Les langues dans lesquelles on peut voir la carte : toucher un drapeau change l'image et le nom. */
@Composable
internal fun PrintedLanguages(
    printed: List<FfiPrintedCard>,
    shown: String?,
    modifier: Modifier = Modifier,
    alignment: Alignment.Horizontal = Alignment.CenterHorizontally,
    onShow: (String) -> Unit
) {
    if (printed.size < 2) return
    Row(modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(2.dp, alignment)) {
        printed.forEach { card ->
            val active = card.language == shown
            val label = stringResource(R.string.see_card_in, languageName(card.language))
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .selectable(selected = active, role = Role.RadioButton) { onShow(card.language) }
                    .padding(3.dp)
                    .then(if (active) Modifier.border(2.dp, ObsidianPalette.TextPrimary, CircleShape) else Modifier)
                    .background(if (active) ObsidianPalette.SurfaceElevated else Color.Transparent, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(languageFlag(card.language), fontSize = 21.sp, modifier = Modifier.clearAndSetSemantics { contentDescription = label })
            }
        }
    }
}
