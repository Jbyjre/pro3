package me.kavishdevar.librepods

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import me.kavishdevar.librepods.presentation.screens.AppEntry
import me.kavishdevar.librepods.presentation.screens.AppsScreen
import me.kavishdevar.librepods.presentation.screens.BreatheScreen
import me.kavishdevar.librepods.breathing.*
import me.kavishdevar.librepods.presentation.theme.LibrePodsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.github.takahirom.roborazzi.captureRoboImage
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36],application=Application::class,qualifiers="w412dp-h915dp-xxhdpi")
class BreathingUiTest {
    @get:Rule val rule=createComposeRule()
    @Test fun colorAndStillControlsPersistWithoutLosingSelectedApps() {
        val c=org.robolectric.RuntimeEnvironment.getApplication()
        BreathPrefs.prefs(c).edit().clear().commit()
        BreathPrefs.select(c,"fixture.chess",true)
        rule.setContent { LibrePodsTheme(m3eEnabled=false) { BreatheScreen() } }
        rule.onNodeWithText("Tangerine").performScrollTo().performClick().assertIsOff()
        rule.onNodeWithText("Still color layer").performScrollTo().performClick()
        rule.runOnIdle {
            org.junit.Assert.assertEquals(BreathOptions(palettes=BreathPalette.COLORS-BreathPalette.Coral,still=true),BreathPrefs.options(c))
            org.junit.Assert.assertEquals(setOf("fixture.chess"),BreathPrefs.selected(c))
        }
        // An externally changed setting (e.g. the Quick Settings tile) refreshes the actual page.
        rule.runOnIdle { BreathPrefs.setOptions(c,BreathOptions(palettes=setOf(BreathPalette.Lagoon),still=true)) }
        rule.onNodeWithText("Pool").performScrollTo().assertIsOn()
        rule.onNodeWithText("Cobalt").performScrollTo().assertIsOff()
    }
    @Test fun cooldownCardDefaultsToFifteenMinutesAndSavesChanges() {
        val c=org.robolectric.RuntimeEnvironment.getApplication()
        BreathPrefs.prefs(c).edit().clear().commit()
        rule.setContent { LibrePodsTheme(m3eEnabled=false) { BreatheScreen() } }
        rule.onNodeWithText("Cooldown").performScrollTo().assertIsDisplayed()
        rule.onNode(hasText("15 min") and hasClickAction()).performScrollTo().assertIsSelected()
        rule.onNodeWithText("After a pause opens, Breathe waits 15 minutes before opening again — at most 4 times in an hour.").performScrollTo().assertIsDisplayed()
        rule.onRoot().captureRoboImage("build/screenshots/breathe/cooldown-card.png")
        rule.onNode(hasText("30 min") and hasClickAction()).performClick().assertIsSelected()
        rule.runOnIdle { org.junit.Assert.assertEquals(30,BreathPrefs.options(c).graceMinutes) }
        rule.onNode(hasText("Off") and hasClickAction()).performClick().assertIsSelected()
        rule.runOnIdle { org.junit.Assert.assertEquals(0,BreathPrefs.options(c).graceMinutes) }
    }
    @Test fun aChosenAppGetsItsOwnRuleFromItsTuneButtonAndOthersDoNot() {
        val c=org.robolectric.RuntimeEnvironment.getApplication()
        BreathPrefs.prefs(c).edit().clear().commit()
        BreathPrefs.select(c,"fixture.chess",true)
        val apps=listOf(AppEntry("fixture.chess","Chess"),AppEntry("fixture.claude","Claude"))
        rule.setContent { LibrePodsTheme(m3eEnabled=false) { AppsScreen(preset=apps) } }
        rule.onNodeWithContentDescription("Rules for Claude").assertDoesNotExist()
        rule.onNodeWithContentDescription("Rules for Chess").performClick()
        rule.onNodeWithText("Every time").performClick()
        rule.onNodeWithText("10 s").performClick()
        rule.runOnIdle {
            org.junit.Assert.assertEquals(me.kavishdevar.librepods.breathing.AppRule(me.kavishdevar.librepods.breathing.PauseMode.EveryTime,10_000L),BreathPrefs.appRules(c)["fixture.chess"])
        }
        rule.onNodeWithText("Default (New opens)").performClick()
        rule.onNodeWithText("Default (3 s)").performClick()
        rule.runOnIdle { org.junit.Assert.assertTrue("back to the general rule, nothing stored",BreathPrefs.appRules(c).isEmpty()) }
    }
    @Test fun pickerSearchFindsOrdinaryAppsByActualLabel() {
        val apps=listOf(AppEntry("fixture.chess","Chess"),AppEntry("fixture.claude","Claude"),
            AppEntry("fixture.muse","Meta Muse"),AppEntry("fixture.chat","ChatGPT"),
            AppEntry("fixture.scores","ESPN"),AppEntry("fixture.fantasy","ESPN Fantasy"))
        rule.setContent { LibrePodsTheme(m3eEnabled=false) { AppsScreen(preset=apps) } }
        rule.onNode(hasSetTextAction()).performTextInput("espn")
        rule.onNodeWithText("ESPN").assertExists()
        rule.onNodeWithText("ESPN Fantasy").assertExists()
        rule.onNodeWithText("Chess").assertDoesNotExist()
        rule.onNode(hasSetTextAction()).performTextReplacement("muse")
        rule.onNodeWithText("Meta Muse").assertExists()
        rule.onNodeWithText("ESPN").assertDoesNotExist()
    }
    @Test fun wholeRowsSelectAppsAndChosenFilterKeepsSetupManageable() {
        val c = org.robolectric.RuntimeEnvironment.getApplication()
        BreathPrefs.prefs(c).edit().clear().commit()
        org.robolectric.RuntimeEnvironment.setFontScale(1.8f)
        try {
            val apps = listOf(AppEntry("fixture.chess", "Chess"), AppEntry("fixture.fantasy", "ESPN Fantasy Football"))
            rule.setContent { LibrePodsTheme(m3eEnabled = false) { AppsScreen(preset = apps) } }
            rule.onNodeWithText("ESPN Fantasy Football").performClick().assertIsOn()
            org.junit.Assert.assertEquals(setOf("fixture.fantasy"), BreathPrefs.selected(c))
            rule.onNodeWithText("Chosen (1)").performClick().assertIsSelected()
            rule.onNodeWithText("Chess").assertDoesNotExist()
            rule.onNodeWithText("ESPN Fantasy Football").assertIsOn()
            rule.onRoot().captureRoboImage("build/screenshots/breathe/picker-large-text.png")
            rule.onNodeWithText("ESPN Fantasy Football").performClick()
            rule.onNodeWithText("Chosen (0)").assertExists()
            rule.onNodeWithText("Choose apps from All apps to see them here.").assertExists()
            rule.onNodeWithText("All apps").performClick()
            rule.onNodeWithText("Chess").assertExists()
            org.junit.Assert.assertTrue(BreathPrefs.selected(c).isEmpty())
        } finally { org.robolectric.RuntimeEnvironment.setFontScale(1f) }
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp-xxhdpi")
    fun shortScreenWithLargeTextCanReachSearchAndSelectApps() {
        val c = org.robolectric.RuntimeEnvironment.getApplication()
        BreathPrefs.prefs(c).edit().clear().commit()
        org.robolectric.RuntimeEnvironment.setFontScale(1.8f)
        try {
            rule.setContent { LibrePodsTheme(m3eEnabled = false) {
                AppsScreen(preset = listOf(AppEntry("fixture.chess", "Chess"),
                    AppEntry("fixture.fantasy", "ESPN Fantasy Football")))
            } }
            rule.onNode(hasScrollAction() and !hasSetTextAction()).performScrollToNode(hasText("ESPN Fantasy Football"))
            val row = rule.onNodeWithText("ESPN Fantasy Football")
            org.junit.Assert.assertTrue("The row needs at least a 64 dp visible touch target",
                row.fetchSemanticsNode().boundsInRoot.height >= 64f * c.resources.displayMetrics.density)
            row.assertIsDisplayed().performClick().assertIsOn()
            org.junit.Assert.assertEquals(setOf("fixture.fantasy"), BreathPrefs.selected(c))
            rule.onRoot().captureRoboImage("build/screenshots/breathe/picker-short-screen.png")
            rule.onNode(hasScrollAction() and !hasSetTextAction()).performScrollToNode(hasSetTextAction())
            rule.onNode(hasSetTextAction()).performTextInput("chess")
            rule.onNode(hasScrollAction() and !hasSetTextAction()).performScrollToNode(hasText("Chess"))
            rule.onNodeWithText("Chess").assertIsDisplayed().performClick().assertIsOn()
            rule.onRoot().captureRoboImage("build/screenshots/breathe/picker-short-search.png")
            org.junit.Assert.assertEquals(setOf("fixture.fantasy", "fixture.chess"), BreathPrefs.selected(c))
        } finally { org.robolectric.RuntimeEnvironment.setFontScale(1f) }
    }

    @Test fun categoryFiltersAndPerAppWordsWorkInAppsPicker() {
        val c = org.robolectric.RuntimeEnvironment.getApplication()
        BreathPrefs.prefs(c).edit().clear().commit()
        c.getSharedPreferences("breath_seen", 0).edit().clear().commit()
        val apps = listOf(
            AppEntry("fixture.insta", "Instagram", me.kavishdevar.librepods.presentation.screens.AppCategory.Social),
            AppEntry("fixture.yt", "YouTube", me.kavishdevar.librepods.presentation.screens.AppCategory.Video),
            AppEntry("fixture.chess", "Chess", me.kavishdevar.librepods.presentation.screens.AppCategory.Games),
        )
        rule.setContent { LibrePodsTheme(m3eEnabled = false) { AppsScreen(preset = apps) } }
        rule.onNodeWithText("Social").performClick().assertIsSelected()
        rule.onNodeWithText("Instagram").assertExists()
        rule.onNodeWithText("Chess").assertDoesNotExist()
        rule.onNodeWithText("Instagram").performClick().assertIsOn()
        rule.onNodeWithContentDescription("Rules for Instagram").performClick()
        rule.onNodeWithText("Custom").performScrollTo().performClick()
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performScrollTo().performTextInput("Two minutes max")
        rule.runOnIdle {
            org.junit.Assert.assertEquals("Two minutes max", BreathPrefs.appRules(c)["fixture.insta"]?.normalizedWords)
        }
        rule.onNode(hasText("Done") and hasAnyAncestor(isDialog())).performClick()
        rule.onNodeWithText("“Two minutes max”").assertExists()
    }

    @Test fun rhythmCardAndReadyNowCooldownResetWorkOnBreathePage() {
        val c = org.robolectric.RuntimeEnvironment.getApplication()
        BreathPrefs.prefs(c).edit().clear().commit()
        c.getSharedPreferences("breath_seen", 0).edit().clear().commit()
        BreathAccess.gate.reset(); BreathAccess.gate.forgetPauses()
        val now = System.currentTimeMillis()
        BreathHistory.record(c, "fixture.chess", now, 5_000L)
        rule.setContent { LibrePodsTheme(m3eEnabled = false) { BreatheScreen() } }
        rule.waitUntil(3_000) { rule.onAllNodesWithText("Your rhythm").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Your rhythm").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("1 pause today · 5s of space").assertIsDisplayed()
        rule.onNodeWithText("Ready now").performScrollTo().performClick()
        rule.waitUntil(3_000) { BreathHistory.lastPause(c) == null }
        rule.onNodeWithText("Ready now").assertDoesNotExist()
    }

}
