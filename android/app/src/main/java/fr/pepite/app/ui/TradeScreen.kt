package fr.pepite.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import fr.pepite.app.R
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import kotlinx.coroutines.delay
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiTradeBalance
import uniffi.pricedex_ffi.FfiTradeItem
import uniffi.pricedex_ffi.FfiTradeRecord
import uniffi.pricedex_ffi.PriceDexEngine
import kotlin.math.abs

private const val SIDE_MINE = "mine"
private const val SIDE_PARTNER = "partner"

/**
 * Échange entre deux collectionneurs, en trois gestes : je pose ce que je donne, ce que je
 * reçois, la balance dit si c'est équitable ; l'autre scanne le QR et voit la même table de son
 * côté ; chacun valide.
 */
@Composable
internal fun TradeRoomScreen(
    engine: PriceDexEngine,
    balance: FfiTradeBalance,
    items: List<FfiTradeItem>,
    qrUri: String?,
    defaultCards: List<FfiCard>,
    myCards: List<FfiCard>,
    history: List<FfiTradeRecord>,
    onBack: () -> Unit,
    onAddItem: (String, FfiCard) -> Unit,
    onRemoveItem: (String) -> Unit,
    onCompleteTrade: () -> Unit,
    onReset: () -> Unit
) {
    val mine = items.filter { it.side == SIDE_MINE }
    val theirs = items.filter { it.side == SIDE_PARTNER }
    var pickerSide by remember { mutableStateOf<String?>(null) }
    var showQr by remember { mutableStateOf(false) }
    var confirmComplete by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        TradeTopBar(roomCode = balance.roomCode, canReset = items.isNotEmpty(), onBack = onBack, onReset = onReset)
        Spacer(Modifier.height(12.dp))
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            modifier = Modifier.weight(1f)
        ) {
            item { TradeBalanceCard(balance = balance, hasMine = mine.isNotEmpty(), hasTheirs = theirs.isNotEmpty()) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    TradeSideColumn(
                        title = stringResource(R.string.trade_i_give),
                        items = mine,
                        currency = balance.currency,
                        accent = ObsidianPalette.Accent,
                        onAdd = { pickerSide = SIDE_MINE },
                        onRemove = onRemoveItem,
                        modifier = Modifier.weight(1f)
                    )
                    TradeSideColumn(
                        title = stringResource(R.string.trade_i_receive),
                        items = theirs,
                        currency = balance.currency,
                        accent = ObsidianPalette.Sky,
                        onAdd = { pickerSide = SIDE_PARTNER },
                        onRemove = onRemoveItem,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { showQr = true },
                        enabled = qrUri != null && items.isNotEmpty(),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, ObsidianPalette.Border),
                        modifier = Modifier.fillMaxWidth().height(50.dp)
                    ) {
                        Icon(Icons.Rounded.QrCode2, contentDescription = null, tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.trade_show_qr), color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = { confirmComplete = true },
                        enabled = items.isNotEmpty(),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent),
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.trade_validate), fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (items.isEmpty()) {
                item { TradeHowItWorks() }
            }
            if (history.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.trade_recent).uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.TextMuted,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                items(history.take(3), key = { it.id }) { rec -> TradeHistoryRow(rec) }
            }
        }
    }

    pickerSide?.let { side ->
        TradeCardPicker(
            engine = engine,
            title = stringResource(if (side == SIDE_MINE) R.string.trade_pick_give else R.string.trade_pick_receive),
            // « Je donne » part de ma collection ; « Je reçois » du catalogue. La recherche couvre tout.
            defaultCards = if (side == SIDE_MINE && myCards.isNotEmpty()) myCards else defaultCards,
            onPick = { card ->
                onAddItem(side, card)
                pickerSide = null
            },
            onDismiss = { pickerSide = null }
        )
    }

    if (showQr && qrUri != null) {
        TradeQrDialog(qrUri = qrUri, onDismiss = { showQr = false })
    }

    if (confirmComplete) {
        AlertDialog(
            onDismissRequest = { confirmComplete = false },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            textContentColor = ObsidianPalette.TextSecondary,
            title = { Text(stringResource(R.string.trade_validate_q)) },
            text = {
                Text(
                    pluralStringResource(R.plurals.trade_validate_received, theirs.sumOf { it.quantity.toInt() }, theirs.sumOf { it.quantity.toInt() }) + "\n" +
                        pluralStringResource(R.plurals.trade_validate_given, mine.sumOf { it.quantity.toInt() }, mine.sumOf { it.quantity.toInt() })
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmComplete = false
                    onCompleteTrade()
                }) { Text(stringResource(R.string.trade_validate), color = ObsidianPalette.Accent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmComplete = false }) { Text(stringResource(R.string.cancel), color = ObsidianPalette.TextMuted) }
            }
        )
    }
}

@Composable
private fun TradeTopBar(roomCode: String, canReset: Boolean, onBack: () -> Unit, onReset: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(onClick = onBack, shape = RoundedCornerShape(10.dp), color = ObsidianPalette.Surface, border = BorderStroke(1.dp, ObsidianPalette.Border)) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(R.string.back),
                tint = ObsidianPalette.TextPrimary,
                modifier = Modifier.padding(8.dp).size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.trade_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = ObsidianPalette.TextPrimary)
            Text(stringResource(R.string.trade_room, roomCode), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
        }
        if (canReset) {
            Surface(onClick = onReset, shape = RoundedCornerShape(50), color = ObsidianPalette.Surface, border = BorderStroke(1.dp, ObsidianPalette.Border)) {
                Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = ObsidianPalette.TextSecondary, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.trade_new), style = MaterialTheme.typography.labelMedium, color = ObsidianPalette.TextSecondary)
                }
            }
        }
    }
}

/**
 * La balance : ce que je donne à gauche, ce que je reçois à droite, une barre qui penche du
 * côté le plus lourd, et le verdict en clair (équilibré, je gagne tant, je donne tant de plus).
 */
@Composable
private fun TradeBalanceCard(balance: FfiTradeBalance, hasMine: Boolean, hasTheirs: Boolean) {
    val give = balance.myTotalCents
    val receive = balance.partnerTotalCents
    val total = (give + receive).coerceAtLeast(1L)
    val giveShare by animateFloatAsState(
        targetValue = if (give + receive == 0L) 0.5f else give.toFloat() / total,
        animationSpec = tween(500),
        label = "giveShare"
    )
    val balanced = balance.imbalancePercent <= 5f
    val delta = balance.deltaForMeCents
    val (verdict, verdictColor) = when {
        !hasMine || !hasTheirs -> stringResource(R.string.trade_verdict_empty) to ObsidianPalette.TextMuted
        balanced -> stringResource(R.string.trade_verdict_balanced) to ObsidianPalette.Gain
        delta > 0 -> stringResource(R.string.trade_verdict_win, formatMoney(abs(delta), balance.currency)) to ObsidianPalette.Gain
        else -> stringResource(R.string.trade_verdict_lose, formatMoney(abs(delta), balance.currency)) to ObsidianPalette.Danger
    }
    HairlineCard(cornerRadius = 22.dp, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BalanceAmount(stringResource(R.string.trade_i_give), give, balance.currency, ObsidianPalette.Accent, Alignment.Start, Modifier.weight(1f))
                Box(
                    modifier = Modifier.size(40.dp).clip(CircleShape).background(ObsidianPalette.SurfaceElevated),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.SwapHoriz, contentDescription = null, tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(22.dp))
                }
                BalanceAmount(stringResource(R.string.trade_i_receive), receive, balance.currency, ObsidianPalette.Sky, Alignment.End, Modifier.weight(1f))
            }
            // Barre de balance : chaque côté prend la part de sa valeur ; le trait central marque l'équilibre.
            Box(modifier = Modifier.fillMaxWidth().height(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(50)),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    val empty = give + receive == 0L
                    Box(
                        Modifier
                            .weight(giveShare.coerceIn(0.02f, 0.98f))
                            .fillMaxHeight()
                            .background(if (empty) ObsidianPalette.BorderSubtle else ObsidianPalette.Accent)
                    )
                    Box(
                        Modifier
                            .weight((1f - giveShare).coerceIn(0.02f, 0.98f))
                            .fillMaxHeight()
                            .background(if (empty) ObsidianPalette.BorderSubtle else ObsidianPalette.Sky)
                    )
                }
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .width(2.dp)
                        .height(18.dp)
                        .background(ObsidianPalette.TextPrimary.copy(alpha = 0.55f))
                )
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = verdictColor.copy(alpha = 0.12f),
                modifier = Modifier.align(Alignment.CenterHorizontally)
            ) {
                Text(
                    text = verdict,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = verdictColor,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                )
            }
        }
    }
}

@Composable
private fun BalanceAmount(label: String, cents: Long, currency: String, accent: Color, align: Alignment.Horizontal, modifier: Modifier) {
    Column(modifier = modifier, horizontalAlignment = align) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
            Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(
            text = formatMoney(cents, currency),
            style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            color = ObsidianPalette.TextPrimary,
            maxLines = 1
        )
    }
}

/** Un côté de la table : ses cartes (image, nom, prix, retrait) et une tuile « Ajouter ». */
@Composable
private fun TradeSideColumn(
    title: String,
    items: List<FfiTradeItem>,
    currency: String,
    accent: Color,
    onAdd: () -> Unit,
    onRemove: (String) -> Unit,
    modifier: Modifier
) {
    Column(modifier = modifier.animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = ObsidianPalette.TextPrimary)
            if (items.isNotEmpty()) {
                Text("${items.sumOf { it.quantity.toInt() }}", style = MaterialTheme.typography.labelMedium, color = ObsidianPalette.TextMuted)
            }
        }
        items.forEach { item ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ObsidianPalette.Surface,
                border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(modifier = Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CardArtworkImage(
                        imageUrl = item.imageUrl,
                        cardName = item.displayName,
                        cardNumber = "",
                        thumbnail = true,
                        compactPlaceholder = true,
                        modifier = Modifier.width(34.dp).height(47.dp).clip(RoundedCornerShape(4.dp))
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = ObsidianPalette.TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (item.unitValueCents > 0) {
                                formatMoney(item.unitValueCents * item.quantity.toLong(), currency)
                            } else {
                                stringResource(R.string.trade_no_price)
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = if (item.unitValueCents > 0) ObsidianPalette.TextSecondary else ObsidianPalette.Danger
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.remove),
                        tint = ObsidianPalette.TextMuted,
                        modifier = Modifier.size(28.dp).clip(CircleShape).clickable { onRemove(item.itemId) }.padding(6.dp)
                    )
                }
            }
        }
        // Tuile d'ajout, en pointillés de la couleur du côté.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (items.isEmpty()) 120.dp else 52.dp)
                .clip(RoundedCornerShape(12.dp))
                .border(BorderStroke(1.5.dp, accent.copy(alpha = 0.5f)), RoundedCornerShape(12.dp))
                .background(accent.copy(alpha = 0.06f))
                .clickable(onClick = onAdd),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(30.dp).clip(CircleShape).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                }
                if (items.isEmpty()) {
                    Text(stringResource(R.string.trade_add_card), style = MaterialTheme.typography.labelMedium, color = accent, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** Les trois gestes, montrés tant que la table est vide. */
@Composable
private fun TradeHowItWorks() {
    HairlineCard(cornerRadius = 18.dp, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.trade_how_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = ObsidianPalette.TextPrimary)
            listOf(R.string.trade_how_1, R.string.trade_how_2, R.string.trade_how_3).forEachIndexed { index, res ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(24.dp).clip(CircleShape).background(ObsidianPalette.AccentTint), contentAlignment = Alignment.Center) {
                        Text("${index + 1}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = ObsidianPalette.Accent)
                    }
                    Text(stringResource(res), style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun TradeHistoryRow(rec: FfiTradeRecord) {
    HairlineCard(cornerRadius = 12.dp, modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Rounded.SwapHoriz, contentDescription = null, tint = ObsidianPalette.TextMuted, modifier = Modifier.size(18.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.trade_received, rec.partnerSummary), style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.trade_room, rec.roomCode), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
            }
            Text(
                "${formatMoney(rec.myTotalCents, rec.currency)} ⇄ ${formatMoney(rec.partnerTotalCents, rec.currency)}",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = ObsidianPalette.TextSecondary
            )
        }
    }
}

/** Le QR en grand, avec ce que l'autre doit faire. */
@Composable
private fun TradeQrDialog(qrUri: String, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(26.dp), color = ObsidianPalette.Surface) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(stringResource(R.string.trade_qr_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = ObsidianPalette.TextPrimary)
                Box(Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).padding(12.dp)) {
                    QrCodeView(content = qrUri, size = 232.dp)
                }
                Text(
                    stringResource(R.string.trade_qr_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = ObsidianPalette.TextSecondary,
                    textAlign = TextAlign.Center
                )
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.close), color = ObsidianPalette.Accent, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

/** Choix d'une carte à poser sur la table : recherche et liste avec image et cote. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TradeCardPicker(
    engine: PriceDexEngine,
    title: String,
    defaultCards: List<FfiCard>,
    onPick: (FfiCard) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var results by remember(defaultCards) { mutableStateOf(defaultCards.take(40)) }
    LaunchedEffect(query, defaultCards) {
        val q = query.trim()
        results = if (q.isEmpty()) {
            defaultCards.take(40)
        } else {
            delay(150)
            onEngine { runCatching { engine.searchCards(q, 30u) }.getOrDefault(emptyList()) }
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ObsidianPalette.Surface
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = ObsidianPalette.TextPrimary)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.search_trade_card_hint), color = ObsidianPalette.TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted, modifier = Modifier.size(19.dp)) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.clear), tint = ObsidianPalette.TextMuted, modifier = Modifier.size(18.dp))
                        }
                    }
                } else null,
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = ObsidianPalette.Background,
                    unfocusedContainerColor = ObsidianPalette.Background,
                    focusedBorderColor = ObsidianPalette.Accent,
                    unfocusedBorderColor = ObsidianPalette.Border,
                    focusedTextColor = ObsidianPalette.TextPrimary,
                    unfocusedTextColor = ObsidianPalette.TextPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 28.dp),
                modifier = Modifier.fillMaxWidth().height(460.dp)
            ) {
                items(results, key = { it.id }) { card ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onPick(card) }
                            .padding(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CardArtworkImage(
                            imageUrl = card.imageUrl,
                            cardName = card.name,
                            cardNumber = card.number,
                            thumbnail = true,
                            compactPlaceholder = true,
                            modifier = Modifier.width(38.dp).height(53.dp).clip(RoundedCornerShape(5.dp))
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(card.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(numberTag(card.number).orEmpty(), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                        }
                        Text(
                            card.marketPriceEurCents?.let { formatMoney(it, "EUR") } ?: stringResource(R.string.trade_no_price),
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                            color = ObsidianPalette.TextPrimary
                        )
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = ObsidianPalette.Accent, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}
