package org.mcrf.client

import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherThemeIconsTest {
    @Test fun launcherAliasesMatchThemeFamilies() {
        assertEquals(0, LauncherIcons.forTheme(HomeUiTheme.Family.CLASSIC))
        assertEquals(15, LauncherIcons.forTheme(HomeUiTheme.Family.EXPRESSIVE))
        assertEquals(16, LauncherIcons.forTheme(HomeUiTheme.Family.ORBIT))
    }
}
