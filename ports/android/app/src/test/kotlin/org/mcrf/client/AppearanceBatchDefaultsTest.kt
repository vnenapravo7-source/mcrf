package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class AppearanceBatchDefaultsTest {
    @Test fun firstChoiceIsForFreshInstallAndNeverForExistingOrRestoredSettings() {
        assertTrue(ExperienceFirstLaunch.fresh(emptySet(),false))
        assertTrue(ExperienceFirstLaunch.fresh(setOf(SafeModeStore.KEY,"restoreAppliedGeneration"),false))
        assertTrue(ExperienceFirstLaunch.fresh(setOf("anubisExistingInstallAtCompanionIntro"),false))
        assertFalse(ExperienceFirstLaunch.fresh(setOf("anubisExistingInstallAtCompanionIntro","selected"),false))
        assertFalse(ExperienceFirstLaunch.fresh(emptySet(),true))
        for(key in listOf(ExperienceModeStore.KEY,"selected",AppTypography.INTERFACE,HomeUiTheme.MODE_KEY))
            assertFalse(key,ExperienceFirstLaunch.fresh(setOf(key),false))
    }
    @Test fun newDefaultsRetainExplicitNavigationAndPreviousBundledFonts() {
        assertEquals("Jura",AppTypography.DEFAULT)
        assertTrue(AppTypography.displayChoices.containsKey("MatrixSansPrint"))
        assertTrue(AppTypography.displayChoices.containsKey("Jura"))
        assertEquals(BottomNavigationStyle.BOTTOM,BottomNavigationStyle.position(null))
        assertEquals(BottomNavigationStyle.TOP,BottomNavigationStyle.position(BottomNavigationStyle.TOP))
    }
    @Test fun glitchSpeedIsSharedMonotoneBoundedAndKeepsOriginalTimingAtOneX() {
        assertEquals(560L,GlitchAnimationSpeed.duration(100))
        assertEquals(1120L,GlitchAnimationSpeed.duration(50))
        assertEquals(280L,GlitchAnimationSpeed.duration(200))
        assertEquals(1120L,GlitchAnimationSpeed.duration(Int.MIN_VALUE))
        assertEquals(280L,GlitchAnimationSpeed.duration(Int.MAX_VALUE))
        assertTrue((50..190 step 10).all {GlitchAnimationSpeed.duration(it)>GlitchAnimationSpeed.duration(it+10)})
    }
    @Test fun compactCaptionUsesOnlyValidLiveStreamCountsAndRetainsPendingAndFailureStates() {
        assertEquals("Подключено · 1 поток",CompactConnectionText.caption(true,false,"VPN подключён",1))
        assertEquals("Подключено · 22 потока",CompactConnectionText.caption(true,false,"VPN подключён",22))
        assertEquals("Подключено · 12 потоков",CompactConnectionText.caption(true,false,"VPN подключён",12))
        assertEquals("Подключено",CompactConnectionText.caption(true,false,"VPN подключён",null))
        assertEquals("Подключено",CompactConnectionText.caption(true,false,"VPN подключён",-1))
        assertEquals("Восстановление соединения…",CompactConnectionText.caption(false,true,"Восстановление соединения…",42))
        assertEquals("Ошибка",CompactConnectionText.caption(false,false,"Ошибка\nПодробности",42))
    }
}
