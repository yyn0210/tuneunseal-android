package com.janeluo.tuneunseal.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TopDestinationNavigationTest {

    @Test
    fun `five top-level destinations include online in the reserved slot`() {
        val routes = TopDestination.entries.map { it.route }
        assertEquals(listOf("home", "library", "online", "plugins", "settings"), routes)
        assertEquals(5, TopDestination.entries.size)
        assertEquals(Routes.ONLINE, TopDestination.ONLINE.route)
        assertEquals("online", Routes.ONLINE)
        assertEquals(routes.toSet(), TOP_ROUTES)
    }
}
