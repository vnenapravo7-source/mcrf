package org.mcrf.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpressiveBackdropTest {
    @Test fun frostIsAvailableOnlyOnSupportedCompactSecondaryScreens() {
        assertTrue(ExpressiveBackdrop.enabled(31,699,home=false,enabled=true))
        assertFalse(ExpressiveBackdrop.enabled(30,390,home=false,enabled=true))
        assertFalse(ExpressiveBackdrop.enabled(37,700,home=false,enabled=true))
        assertFalse(ExpressiveBackdrop.enabled(37,390,home=true,enabled=true))
        assertFalse(ExpressiveBackdrop.enabled(37,390,home=false,enabled=false))
    }

    @Test fun wallpaperKeepsColorUnlessOfflineGrayscaleIsEnabled() {
        assertEquals(1f,ExpressiveWallpaper.saturation(enabled=false,connected=false),0f)
        assertEquals(1f,ExpressiveWallpaper.saturation(enabled=true,connected=true),0f)
        assertEquals(0f,ExpressiveWallpaper.saturation(enabled=true,connected=false),0f)
        assertEquals(1f,ExpressiveWallpaper.zoom(home=true,blurPercent=100),0f)
        assertEquals(1.08f,ExpressiveWallpaper.zoom(home=false,blurPercent=0),.00001f)
        assertEquals(1.104f,ExpressiveWallpaper.zoom(home=false,blurPercent=30),.00001f)
    }

    @Test fun powerWaveFollowsStartReadyAndStopInsteadOfTheActiveFlag() {
        val idle=ExpressivePowerButton.Phase.from(connected=false,starting=false,stopping=false,active=false)
        val paused=ExpressivePowerButton.Phase.from(connected=false,starting=false,stopping=false,active=true)
        val starting=ExpressivePowerButton.Phase.from(connected=false,starting=true,stopping=false,active=false)
        val connected=ExpressivePowerButton.Phase.from(connected=true,starting=false,stopping=false,active=true)
        val stopping=ExpressivePowerButton.Phase.from(connected=true,starting=true,stopping=true,active=true)
        assertEquals(ExpressivePowerButton.Phase.IDLE,idle)
        assertEquals(ExpressivePowerButton.Phase.PAUSED,paused)
        assertEquals(ExpressivePowerButton.Phase.STARTING,starting)
        assertEquals(ExpressivePowerButton.Phase.CONNECTED,connected)
        assertEquals(ExpressivePowerButton.Phase.STOPPING,stopping)
        assertFalse(paused.transitioning)
        assertTrue(starting.tonal&&starting.transitioning)
        assertFalse(connected.transitioning)
        assertTrue(stopping.transitioning)
    }

    @Test fun pillFaceResizeKeepsTheGapWhileTheWidthsExchange() {
        val wide=ExpressiveNavigationBar.Slot(20,12,190,76)
        val narrow=ExpressiveNavigationBar.Slot(202,12,266,76)
        val back=ExpressiveNavigationBar.Slot(15,12,79,76)
        val categories=ExpressiveNavigationBar.Slot(91,12,281,76)
        for(step in 0..20) {
            val progress=ExpressiveNavigationBar.springFraction(step/20f)
            val first=wide.interpolate(back,progress)
            val second=narrow.interpolate(categories,progress)
            assertEquals(12,second.left-first.right)
            assertTrue(first.right>first.left&&second.right>second.left)
        }
        assertEquals(back,wide.interpolate(back,ExpressiveNavigationBar.springFraction(1f)))
    }

    @Test fun swipesStayWithinTheVisibleTabGroupAndHonorRtl() {
        val tabs=ExpressiveNavigationBar.mainTabs
        val servers=ClientSettingsNavigation.SERVERS
        val routes=ClientSettingsNavigation.ROUTES
        val traffic=ClientSettingsNavigation.TRAFFIC
        assertEquals(servers,ExpressiveNavigationBar.adjacent(tabs,ConnectionAppearance.TAB,swipeLeft=true,rtl=false))
        assertEquals(routes,ExpressiveNavigationBar.adjacent(tabs,servers,swipeLeft=true,rtl=false))
        assertEquals(traffic,ExpressiveNavigationBar.adjacent(tabs,routes,swipeLeft=true,rtl=false))
        assertEquals(routes,ExpressiveNavigationBar.adjacent(tabs,servers,swipeLeft=false,rtl=true))
        assertEquals(servers,ExpressiveNavigationBar.adjacent(tabs,routes,swipeLeft=true,rtl=true))
        assertEquals(null,ExpressiveNavigationBar.adjacent(tabs,traffic,swipeLeft=true,rtl=false))
        assertEquals(null,ExpressiveNavigationBar.adjacent(tabs,ClientSettingsNavigation.ROOT,swipeLeft=true,rtl=false))
    }

    @Test fun routingTabKeepsItsSelectionAndUsesTheLastRulesOrSchedulePage() {
        val routes=ClientSettingsNavigation.ROUTES
        val schedule=ClientSettingsNavigation.SCHEDULE
        assertEquals(routes,ClientSettingsNavigation.mainTab(schedule))
        assertEquals(routes,ClientSettingsNavigation.mainTab(ClientSettingsNavigation.ANUBIS))
        assertEquals(routes,ClientSettingsNavigation.bottomTarget(routes,null))
        assertEquals(schedule,ClientSettingsNavigation.bottomTarget(routes,schedule))
    }
}
