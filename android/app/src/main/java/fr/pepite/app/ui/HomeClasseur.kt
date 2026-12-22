package fr.pepite.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.ui.theme.ObsidianPalette

/** Accueil « Classeur » : la page en cours, avec ses cases vides à remplir. */
@Composable
internal fun ClasseurHome(data: HomeData, actions: HomeActions) {
    val binders = remember(data.items, data.sets, data.ownedBySet) { setBinders(data.items, data.sets, data.ownedBySet) }
    var openSetId by rememberSaveable { mutableStateOf<String?>(null) }
    val open = binders.firstOrNull { it.set.id == openSetId } ?: binders.firstOrNull()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { HomeHeader(actions, data.alerts.size) }
        item {
            Box(Modifier.fillMaxWidth().height(if (data.history.isEmpty()) 72.dp else 108.dp)) {
                if (data.history.isNotEmpty()) {
                    ValueCurve(
                        points = data.history,
                        description = data.curveDescription(),
                        strokeWidth = 2.dp,
                        modifier = Modifier.fillMaxWidth().height(52.dp).align(Alignment.BottomCenter)
                    )
                }
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            data.total,
                            style = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold),
                            color = ObsidianPalette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            data.changeText(),
                            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                            color = if (data.privacy) ObsidianPalette.TextMuted else gainColor(data.change.first),
                            maxLines = 1
                        )
                    }
                    PrivacyButton(data.privacy, actions.onTogglePrivacy)
                }
            }
        }
        if (data.history.isNotEmpty()) {
            item { RangeRow(HomeRange.entries, data.range, { it.labelRes }, actions.onRange) }
        }
        item { HomeNotices(data, actions, Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 16.dp)) }
        if (open == null) {
            item { EmptyCollection(actions.onSearch, actions.onImport, Modifier.padding(20.dp)) }
        } else {
            item {
                BinderSpread(
                    engine = data.engine,
                    binders = binders,
                    selected = open,
                    revision = data.revision,
                    onSelect = { openSetId = it.set.id },
                    onOpenCard = actions.onOpenCard,
                    onWishlistChanged = actions.onCollectionChanged,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                )
            }
        }
        item { HomeFooter(data, actions, Modifier.padding(start = 20.dp, end = 20.dp, top = 28.dp)) }
    }
}
