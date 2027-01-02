package com.janeluo.tuneunseal.plugin

import android.content.Context
import com.janeluo.tuneunseal.feature.plugins.PluginPermissionPromptController
import com.janeluo.tuneunseal.model.PluginManifest
import com.janeluo.tuneunseal.plugin.file.AndroidPluginDocumentIoProvider
import com.janeluo.tuneunseal.plugin.host.PermissionRequest
import com.janeluo.tuneunseal.plugin.host.PluginManager
import com.janeluo.tuneunseal.plugin.host.canPersistAlwaysAllowNetwork
import com.janeluo.tuneunseal.plugin.host.persistAlwaysAllowNetwork
import com.janeluo.tuneunseal.plugin.secret.AndroidKeystoreSecretCipher
import com.janeluo.tuneunseal.store.Store
import com.janeluo.tuneunseal.store.StoreRoots

/** Result of composing the plugin host: manager + foreground permission prompt controller. */
data class PluginHostBinding(
    val manager: PluginManager,
    val prompter: PluginPermissionPromptController,
)

/**
 * Production helpers for the foreground "always allow" decision, kept free of
 * Android types so the app JVM tests exercise the same wiring used in production.
 */
internal object PluginHostWiringRules {
    /** Find the installed, valid manifest for [pluginId]. */
    fun manifestFor(manager: PluginManager, pluginId: String): PluginManifest? =
        runCatching { manager.scan().firstOrNull { it.id == pluginId && it.valid }?.manifest }.getOrNull()

    /** True only when an "always allow" choice can actually be persisted for this request. */
    fun canPersistAlways(manager: PluginManager, request: PermissionRequest): Boolean {
        if (request !is PermissionRequest.Network) return false
        val manifest = manifestFor(manager, request.pluginId) ?: return false
        val current = runCatching { manager.loadGrants(manifest) }.getOrNull() ?: return false
        return canPersistAlwaysAllowNetwork(manifest, current, request.host)
    }

    /**
     * Persist ALL matching manifest host patterns as ALLOW. Returns false (and
     * writes nothing) when the request is not persistable or the grant save fails.
     * [saveGrants] defaults to [PluginManager.updateGrants]; tests inject failure.
     */
    fun onAlwaysAllow(
        manager: PluginManager,
        request: PermissionRequest,
        saveGrants: ((PluginManifest, com.janeluo.tuneunseal.model.PluginGrants) -> Unit)? = null,
    ): Boolean {
        if (request !is PermissionRequest.Network) return false
        val manifest = manifestFor(manager, request.pluginId) ?: return false
        return try {
            val current = manager.loadGrants(manifest)
            val save: (PluginManifest, com.janeluo.tuneunseal.model.PluginGrants) -> Unit =
                saveGrants ?: { m, updated -> manager.updateGrants(m, updated) }
            persistAlwaysAllowNetwork(manifest, current, request.host) { updated ->
                save(manifest, updated)
            } != null
        } catch (_: Exception) {
            false
        }
    }
}

/** Builds the production M4 plugin host (Android Keystore cipher, SAF doc IO, store). */
object PluginHostWiring {
    @Volatile
    private var cached: PluginHostBinding? = null

    /** Process-wide binding so the UI and the debug CLI entry share one runtime cache. */
    fun get(context: Context): PluginHostBinding =
        cached ?: synchronized(this) {
            cached ?: create(context.applicationContext).also { cached = it }
        }

    private fun create(app: Context): PluginHostBinding {
        val store = Store(StoreRoots.appPrivate(app.filesDir, app.cacheDir))
        val documentIo = AndroidPluginDocumentIoProvider(app)
        lateinit var managerRef: PluginManager
        val prompter = PluginPermissionPromptController(
            canPersistAlways = { request -> PluginHostWiringRules.canPersistAlways(managerRef, request) },
            onAlwaysAllow = { request -> PluginHostWiringRules.onAlwaysAllow(managerRef, request) },
        )
        val manager = PluginManager(
            store = store,
            documentIoProvider = documentIo,
            directoryChecker = documentIo,
            cipher = AndroidKeystoreSecretCipher(),
            prompter = prompter,
        )
        managerRef = manager
        return PluginHostBinding(manager = manager, prompter = prompter)
    }
}
