package fr.pepite.app.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.Interests
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette

private const val PREFS = "pricedex_prefs"
private const val KEY_ONBOARDING_DONE = "onboarding_done"
private const val KEY_CARD_LANGUAGE = "card_language"
private const val KEY_CARD_GOALS = "card_goals"
private const val KEY_FIRST_SCAN_DONE = "first_step_scan"
private const val KEY_FIRST_STEPS_HIDDEN = "first_steps_hidden"

/** Ce que l'utilisateur fait de ses cartes (plusieurs choix possibles) : l'accueil s'y adapte. */
enum class CardGoal { COLLECT, PLAY, INVEST, SELL }

fun cardGoals(context: Context): Set<CardGoal> =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CARD_GOALS, "").orEmpty()
        .split(',')
        .mapNotNull { name -> CardGoal.entries.firstOrNull { it.name == name } }
        .toSet()

/** Premier scan réussi : coche « Scanner une carte » dans les premiers pas. */
fun markFirstScanDone(context: Context) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_FIRST_SCAN_DONE, true).apply()
}

fun isFirstScanDone(context: Context): Boolean =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_FIRST_SCAN_DONE, false)

fun areFirstStepsHidden(context: Context): Boolean =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_FIRST_STEPS_HIDDEN, false)

fun setFirstStepsHidden(context: Context, hidden: Boolean) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_FIRST_STEPS_HIDDEN, hidden).apply()
}

/** Where the user wants to go when the onboarding ends. */
enum class OnboardingExit { HOME, SCANNER, SEARCH }

fun isOnboardingDone(context: Context): Boolean =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ONBOARDING_DONE, false)

/** Langue proposée à l'ajout : celle d'une extension qui n'en a qu'une, sinon celle choisie à la prise en main. */
fun defaultAddLanguage(context: Context, cardId: String): String =
    singleLanguage(cardId) ?: context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CARD_LANGUAGE, null) ?: "FR"

/**
 * First-launch guide in four steps: what the user does with their cards, the language of
 * their cards, then the two ways to add a first card (scanner or search). Shown once;
 * "Plus tard" skips it, and "Revoir le tuto" in the More tab shows it again.
 */
@Composable
fun OnboardingScreen(onFinish: (OnboardingExit) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    var step by remember { mutableIntStateOf(0) }
    var language by remember { mutableStateOf(prefs.getString(KEY_CARD_LANGUAGE, "FR") ?: "FR") }
    var goals by remember { mutableStateOf(cardGoals(context)) }

    fun finish(exit: OnboardingExit) {
        prefs.edit()
            .putString(KEY_CARD_LANGUAGE, language)
            .putString(KEY_CARD_GOALS, goals.joinToString(",") { it.name })
            .putBoolean(KEY_ONBOARDING_DONE, true)
            .apply()
        onFinish(exit)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .systemBarsPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StepDots(current = step, total = 4)
            TextButton(onClick = { finish(OnboardingExit.HOME) }) {
                Text(stringResource(R.string.onboarding_later), color = ObsidianPalette.TextSecondary)
            }
        }

        when (step) {
            0 -> OnboardingStep(
                icon = Icons.Rounded.Interests,
                title = stringResource(R.string.onboarding_goals_title),
                body = stringResource(R.string.onboarding_goals_body)
            ) {
                val options = listOf(
                    Triple(CardGoal.COLLECT, Icons.Rounded.CollectionsBookmark, R.string.goal_collect to R.string.goal_collect_hint),
                    Triple(CardGoal.PLAY, Icons.Rounded.SportsEsports, R.string.goal_play to R.string.goal_play_hint),
                    Triple(CardGoal.INVEST, Icons.AutoMirrored.Rounded.TrendingUp, R.string.goal_invest to R.string.goal_invest_hint),
                    Triple(CardGoal.SELL, Icons.Rounded.Sell, R.string.goal_sell to R.string.goal_sell_hint)
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    options.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { (goal, icon, texts) ->
                                GoalOption(
                                    icon = icon,
                                    label = stringResource(texts.first),
                                    hint = stringResource(texts.second),
                                    selected = goal in goals,
                                    modifier = Modifier.weight(1f)
                                ) { goals = if (goal in goals) goals - goal else goals + goal }
                            }
                        }
                    }
                }
            }
            1 -> OnboardingStep(
                icon = Icons.Rounded.Translate,
                title = stringResource(R.string.onboarding_language_title),
                body = stringResource(R.string.onboarding_language_body)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    maxItemsInEachRow = 4
                ) {
                    CARD_LANGUAGES.forEach { code ->
                        val selected = language == code
                        FilterChip(
                            selected = selected,
                            onClick = { language = code },
                            label = { Text("${languageFlag(code)} $code", fontWeight = FontWeight.SemiBold) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ObsidianPalette.AccentTint,
                                selectedLabelColor = ObsidianPalette.Accent,
                                labelColor = ObsidianPalette.TextSecondary
                            )
                        )
                    }
                }
            }
            2 -> OnboardingStep(
                icon = Icons.Rounded.QrCodeScanner,
                title = stringResource(R.string.onboarding_scan_title),
                body = stringResource(R.string.onboarding_scan_body)
            )
            else -> OnboardingStep(
                icon = Icons.Rounded.Search,
                title = stringResource(R.string.onboarding_first_card_title),
                body = stringResource(R.string.onboarding_first_card_body)
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (step) {
                0 -> PrimaryButton(stringResource(R.string.onboarding_next)) { step = 1 }
                1 -> PrimaryButton(stringResource(R.string.onboarding_next)) { step = 2 }
                2 -> {
                    PrimaryButton(stringResource(R.string.onboarding_open_scanner)) { finish(OnboardingExit.SCANNER) }
                    OutlinedButton(
                        onClick = { step = 3 },
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text(stringResource(R.string.onboarding_no_card_at_hand), color = ObsidianPalette.TextPrimary) }
                }
                else -> {
                    PrimaryButton(stringResource(R.string.onboarding_search_card)) { finish(OnboardingExit.SEARCH) }
                    OutlinedButton(
                        onClick = { finish(OnboardingExit.HOME) },
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text(stringResource(R.string.onboarding_explore), color = ObsidianPalette.TextPrimary) }
                }
            }
        }
    }
}

@Composable
private fun OnboardingStep(
    icon: ImageVector,
    title: String,
    body: String,
    extra: @Composable () -> Unit = {}
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Surface(shape = RoundedCornerShape(24.dp), color = ObsidianPalette.AccentTint) {
            Icon(icon, contentDescription = null, tint = ObsidianPalette.Accent, modifier = Modifier.padding(22.dp).size(44.dp))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = ObsidianPalette.TextPrimary,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodyLarge,
            color = ObsidianPalette.TextSecondary,
            textAlign = TextAlign.Center
        )
        extra()
    }
}

@Composable
private fun PrimaryButton(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent)
    ) { Text(label, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun StepDots(current: Int, total: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(total) { i ->
            Box(
                modifier = Modifier
                    .size(width = if (i == current) 22.dp else 8.dp, height = 8.dp)
                    .background(
                        if (i == current) ObsidianPalette.Accent else ObsidianPalette.BorderSubtle,
                        RoundedCornerShape(4.dp)
                    )
            )
        }
    }
}

@Composable
private fun GoalOption(
    icon: ImageVector,
    label: String,
    hint: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) ObsidianPalette.AccentTint else ObsidianPalette.Surface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) ObsidianPalette.Accent else ObsidianPalette.Border)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, contentDescription = null, tint = if (selected) ObsidianPalette.Accent else ObsidianPalette.TextSecondary, modifier = Modifier.size(22.dp))
            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
            Text(hint, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextSecondary, minLines = 2)
        }
    }
}
