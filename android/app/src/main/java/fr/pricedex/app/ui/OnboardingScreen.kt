package fr.pricedex.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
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
import fr.pricedex.app.R
import fr.pricedex.app.ui.theme.ObsidianPalette

private const val PREFS = "pricedex_prefs"
private const val KEY_ONBOARDING_DONE = "onboarding_done"
private const val KEY_CARD_LANGUAGE = "card_language"

/** Where the user wants to go when the onboarding ends. */
enum class OnboardingExit { HOME, SCANNER, SEARCH }

fun isOnboardingDone(context: Context): Boolean =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ONBOARDING_DONE, false)

/** Language pre-selected when adding a card that is not from a Japanese set (chosen at onboarding). */
@Composable
fun preferredCardLanguage(): String {
    val context = LocalContext.current
    return remember {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CARD_LANGUAGE, "FR") ?: "FR"
    }
}

/**
 * First-launch guide in three steps: the language of the user's cards, then the two ways
 * to add a first card (scanner or search). Shown once; "Plus tard" skips it.
 */
@Composable
fun OnboardingScreen(onFinish: (OnboardingExit) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    var step by remember { mutableIntStateOf(0) }
    var language by remember { mutableStateOf(prefs.getString(KEY_CARD_LANGUAGE, "FR") ?: "FR") }

    fun finish(exit: OnboardingExit) {
        prefs.edit()
            .putString(KEY_CARD_LANGUAGE, language)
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
            StepDots(current = step, total = 3)
            TextButton(onClick = { finish(OnboardingExit.HOME) }) {
                Text(stringResource(R.string.onboarding_later), color = ObsidianPalette.TextSecondary)
            }
        }

        when (step) {
            0 -> OnboardingStep(
                icon = Icons.Rounded.Translate,
                title = stringResource(R.string.onboarding_language_title),
                body = stringResource(R.string.onboarding_language_body)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf("FR", "EN", "JP").forEach { code ->
                        val selected = language == code
                        FilterChip(
                            selected = selected,
                            onClick = { language = code },
                            label = { Text(code, fontWeight = FontWeight.SemiBold) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ObsidianPalette.ChampagneTint,
                                selectedLabelColor = ObsidianPalette.ChampagneGold,
                                labelColor = ObsidianPalette.TextSecondary
                            )
                        )
                    }
                }
            }
            1 -> OnboardingStep(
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
                1 -> {
                    PrimaryButton(stringResource(R.string.onboarding_open_scanner)) { finish(OnboardingExit.SCANNER) }
                    OutlinedButton(
                        onClick = { step = 2 },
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
        Surface(shape = RoundedCornerShape(24.dp), color = ObsidianPalette.ChampagneTint) {
            Icon(icon, contentDescription = null, tint = ObsidianPalette.ChampagneGold, modifier = Modifier.padding(22.dp).size(44.dp))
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
        colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Emerald, contentColor = ObsidianPalette.OnEmerald)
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
                        if (i == current) ObsidianPalette.ChampagneGold else ObsidianPalette.BorderSubtle,
                        RoundedCornerShape(4.dp)
                    )
            )
        }
    }
}
