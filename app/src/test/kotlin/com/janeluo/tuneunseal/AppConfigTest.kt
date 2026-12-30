package com.janeluo.tuneunseal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AppConfigTest {
    @Test
    fun applicationIdMatchesAgreedPackage() {
        assertEquals("com.janeluo.tuneunseal", BuildConfig.APPLICATION_ID)
        assertEquals("com.janeluo.tuneunseal", AppConfig.APPLICATION_ID)
    }

    @Test
    fun autoInstallAndUpdateChecksAreDisabledByDefault() {
        assertFalse(AppConfig.AUTO_INSTALL_ENABLED)
        assertFalse(AppConfig.AUTO_CHECK_UPDATES_DEFAULT)
        assertEquals("", AppConfig.DEFAULT_UPDATE_URL)
        assertFalse(AppConfig.PLUGIN_RUNTIME_ENABLED_IN_RELEASE)
    }
}
