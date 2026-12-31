package com.janeluo.tuneunseal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File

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

    @Test
    fun versionCatalogPinsMinSdk28AndCompileTargetSdk36() {
        val catalog = sequenceOf(
            File("../gradle/libs.versions.toml"),
            File("gradle/libs.versions.toml"),
        ).firstOrNull { it.isFile }
        assertNotNull("gradle/libs.versions.toml should be readable from the test working directory", catalog)

        val versions = catalog!!.readLines()
            .mapNotNull { line ->
                Regex("""^(\w+)\s*=\s*"([^"]+)"\s*$""").matchEntire(line.trim())
            }
            .associate { it.groupValues[1] to it.groupValues[2] }

        assertEquals("28", versions["minSdk"])
        assertEquals("36", versions["targetSdk"])
        assertEquals("36", versions["compileSdk"])
    }
}
