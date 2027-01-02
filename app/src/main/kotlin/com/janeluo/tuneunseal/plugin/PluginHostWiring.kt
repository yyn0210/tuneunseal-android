package com.janeluo.tuneunseal.plugin

import android.content.Context
import com.janeluo.tuneunseal.feature.plugins.PluginPermissionPromptController
import com.janeluo.tuneunseal.model.GrantMode
import com.janeluo.tuneunseal.plugin.file.AndroidPluginDocumentIoProvider
import com.janeluo.tuneunseal.plugin.host.PermissionRequest
import com.janeluo.tuneunseal.plugin.host.PluginManager
import com.janeluo.tuneunseal.plugin.secret.AndroidKeystoreSecretCipher
import com.janeluo.tuneunseal.store.Store
import com.janeluo.tuneunseal.store.StoreRoots

/** Result of composing the plugin host: manager + foreground permission prompt controller. */
data class PluginHostBinding(
    val manager: PluginManager,
    val prompter: PluginPermissionPromptController,
)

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
            canPersistAlways = { request -> request is PermissionRequest.Network },
            onAlwaysAllow = { request ->
                if (request !is PermissionRequest.Network) {
                    false
                } else {
                    val entry = managerRef.scan().firstOrNull { it.id == request.pluginId && it.valid }
                    val manifest = entry?.manifest
                    if (manifest == null) {
                        false
                    } else {
                        runCatching {
                            val current = managerRef.loadGrants(manifest)
                            if (current.network[request.host] == null) {
                                false
                            } else {
                                managerRef.updateGrants(
                                    manifest,
                                    current.copy(network = current.network + (request.host to GrantMode.ALLOW)),
                                )
                                true
                            }
                        }.getOrDefault(false)
                    }
                }
            },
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
