package fr.pepite.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import uniffi.pricedex_ffi.FfiLanguagePack

/** Langues dont les cartes s'ajoutent à la demande, et ce qu'on peut en faire. */
internal data class LanguageOffer(
    val packs: List<FfiLanguagePack> = emptyList(),
    /** Langue en cours d'ajout ou de retrait. */
    val busy: String? = null,
    val onAdd: (FfiLanguagePack) -> Unit = {},
    val onRemove: (FfiLanguagePack) -> Unit = {}
)

/** Une section de la Collection : son titre, puis ses familles d'extensions. */
internal fun LazyListScope.familySection(
    section: FamilySection,
    groups: List<FamilyGroup>,
    ownedBySet: Map<String, Int>,
    onOpen: (SeriesFamily) -> Unit
) {
    item(key = "section_${section.name}") { SectionTitle(stringResource(section.titleRes)) }
    items(groups, key = { "family_${section.name}_${it.family.name}" }) { group ->
        FamilyRow(group, ownedBySet) { onOpen(group.family) }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = ObsidianPalette.TextPrimary,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
    )
}

/** Cartes coréennes et chinoises : une ligne par langue, à ajouter ou à retirer. */
@Composable
internal fun LanguagePacks(offer: LanguageOffer) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.other_languages))
        HairlineCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 14.dp)) {
                offer.packs.forEachIndexed { index, pack ->
                    if (index > 0) HorizontalDivider(color = ObsidianPalette.Border)
                    LanguagePackRow(pack, offer)
                }
            }
        }
        Text(
            stringResource(R.string.language_pack_source),
            style = MaterialTheme.typography.bodySmall,
            color = ObsidianPalette.TextMuted
        )
    }
}

@Composable
private fun LanguagePackRow(pack: FfiLanguagePack, offer: LanguageOffer) {
    val name = stringResource(packName(pack.language))
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(languageFlag(pack.language), fontSize = 24.sp, modifier = Modifier.clearAndSetSemantics {})
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = ObsidianPalette.TextPrimary)
            Text(
                listOf(
                    pluralStringResource(R.plurals.set_card_count, pack.cards.toInt(), pack.cards.toInt()),
                    pluralStringResource(R.plurals.series_set_count, pack.sets.toInt(), pack.sets.toInt())
                ).joinToString(", "),
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianPalette.TextSecondary
            )
            Text(
                stringResource(if (pack.prices != null) R.string.language_pack_prices else R.string.language_pack_no_prices),
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianPalette.TextMuted
            )
        }
        val idle = offer.busy == null
        when {
            offer.busy == pack.language -> CircularProgressIndicator(Modifier.size(24.dp), color = ObsidianPalette.Accent, strokeWidth = 2.dp)
            pack.installed -> {
                val label = stringResource(R.string.language_pack_remove, name)
                TextButton(
                    onClick = { offer.onRemove(pack) },
                    enabled = idle,
                    modifier = Modifier.semantics { contentDescription = label }
                ) { Text(stringResource(R.string.remove), color = ObsidianPalette.TextSecondary) }
            }
            else -> {
                val label = stringResource(R.string.language_pack_add, name)
                Button(
                    onClick = { offer.onAdd(pack) },
                    enabled = idle,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent),
                    modifier = Modifier.semantics { contentDescription = label }
                ) { Text(stringResource(R.string.add), fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

private fun packName(language: String): Int = when (language) {
    "KR" -> R.string.language_pack_kr
    "TW" -> R.string.language_pack_tw
    else -> R.string.language_pack_zh
}
