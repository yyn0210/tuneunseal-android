package com.janeluo.tuneunseal.feature.plugins

import com.janeluo.tuneunseal.plugin.host.PermissionRequest
import com.janeluo.tuneunseal.plugin.runtime.PluginRuntimeLimits
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginPermissionPromptControllerTest {

    private fun request(host: String = "api.example.test") =
        PermissionRequest.Network("sample.plugin", host)

    private fun awaitPending(controller: PluginPermissionPromptController): PendingPermissionPrompt {
        val deadline = System.nanoTime() + 2_000_000_000L
        while (controller.pending.value == null && System.nanoTime() < deadline) Thread.sleep(5)
        return controller.pending.value ?: error("prompt did not become pending")
    }

    private fun startConfirm(
        controller: PluginPermissionPromptController,
        request: PermissionRequest = request(),
    ): Pair<Thread, AtomicReference<Boolean>> {
        val result = AtomicReference(false)
        val thread = Thread {
            result.set(controller.confirm(request))
        }.apply { isDaemon = true; start() }
        return thread to result
    }

    @Test
    fun promptTimeoutIsShorterThanPluginCallTimeout() {
        assertEquals(25_000L, PluginPermissionPromptController.DEFAULT_PROMPT_TIMEOUT_MILLIS)
        assertTrue(
            PluginPermissionPromptController.DEFAULT_PROMPT_TIMEOUT_MILLIS <
                PluginRuntimeLimits.DEFAULT_TIMEOUT_MILLIS,
        )
    }

    @Test
    fun alwaysAllowPersistenceFailureKeepsPromptOpenAndSurfacesError() {
        var persistCalls = 0
        val controller = PluginPermissionPromptController(
            canPersistAlways = { true },
            onAlwaysAllow = { persistCalls++; false },
            promptTimeoutMillis = 5_000,
        )
        controller.foregroundAvailable = true
        val req = request()
        val (thread, result) = startConfirm(controller, req)
        val prompt = awaitPending(controller)
        assertTrue(prompt.canAlwaysAllow)

        controller.respond(true, always = true)
        assertEquals(1, persistCalls)
        assertNotNull(controller.pending.value)
        assertTrue(controller.alwaysAllowFailed.value)
        assertFalse(result.get())
        assertTrue(thread.isAlive)

        // Choosing allow-once afterwards resolves the same still-open prompt.
        controller.respond(true, always = false)
        thread.join(2_000)
        assertTrue(result.get())
        assertNull(controller.pending.value)
        assertFalse(controller.alwaysAllowFailed.value)
    }

    @Test
    fun alwaysAllowSuccessPersistsAndResolvesOnce() {
        val persisted = AtomicReference<PermissionRequest?>(null)
        val controller = PluginPermissionPromptController(
            canPersistAlways = { true },
            onAlwaysAllow = { persisted.set(it); true },
            promptTimeoutMillis = 5_000,
        )
        controller.foregroundAvailable = true
        val req = request()
        val (thread, result) = startConfirm(controller, req)
        awaitPending(controller)
        controller.respond(true, always = true)
        thread.join(2_000)
        assertEquals(req, persisted.get())
        assertTrue(result.get())
        assertNull(controller.pending.value)
        assertFalse(controller.alwaysAllowFailed.value)
    }

    @Test
    fun alwaysAllowIsHiddenWhenNotPersistable() {
        var persistCalls = 0
        val controller = PluginPermissionPromptController(
            canPersistAlways = { false },
            onAlwaysAllow = { persistCalls++; true },
            promptTimeoutMillis = 5_000,
        )
        controller.foregroundAvailable = true
        val (thread, result) = startConfirm(controller)
        val prompt = awaitPending(controller)
        assertFalse(prompt.canAlwaysAllow)

        controller.respond(true, always = true)
        assertEquals(0, persistCalls)
        assertNotNull(controller.pending.value)
        assertTrue(controller.alwaysAllowFailed.value)
        assertFalse(result.get())

        controller.respond(false)
        thread.join(2_000)
        assertFalse(result.get())
        assertNull(controller.pending.value)
    }

    @Test
    fun timeoutClearsPendingPromptAndDenies() {
        val controller = PluginPermissionPromptController(
            canPersistAlways = { false },
            onAlwaysAllow = { false },
            promptTimeoutMillis = 150,
        )
        controller.foregroundAvailable = true
        val started = System.nanoTime()
        assertFalse(controller.confirm(request()))
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("elapsed=${elapsedMs}ms", elapsedMs >= 100)
        assertNull(controller.pending.value)
    }

    @Test
    fun cancelPendingDeniesAndClearsPrompt() {
        val controller = PluginPermissionPromptController(
            canPersistAlways = { false },
            onAlwaysAllow = { false },
            promptTimeoutMillis = 5_000,
        )
        controller.foregroundAvailable = true
        val (thread, result) = startConfirm(controller)
        awaitPending(controller)
        controller.cancelPending()
        thread.join(2_000)
        assertFalse(result.get())
        assertNull(controller.pending.value)
    }

    @Test
    fun backgroundRequestDeniesWithoutPrompt() {
        val controller = PluginPermissionPromptController(
            canPersistAlways = { true },
            onAlwaysAllow = { true },
        )
        controller.foregroundAvailable = false
        assertFalse(controller.isAvailable())
        assertFalse(controller.confirm(request()))
        assertNull(controller.pending.value)
    }
}
