package fr.pepite.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Fiche carte : un doigt posé sur la grande image doit faire défiler la page. */
@RunWith(RobolectricTestRunner::class)
class CardImageScrollTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun swipingOnTheCardScrollsThePage() {
        val scroll = ScrollState(0)
        compose.setContent {
            Column(Modifier.fillMaxSize().testTag("page").verticalScroll(scroll)) {
                HoloTiltCardImage(imageUrl = null, contentDescription = "Arcanin")
                Spacer(Modifier.height(2_000.dp))
            }
        }
        compose.onNodeWithTag("page").performTouchInput { swipeUp(startY = 300f, endY = 50f) }
        compose.runOnIdle { assertTrue("défilement : ${scroll.value}", scroll.value > 100) }
    }
}
