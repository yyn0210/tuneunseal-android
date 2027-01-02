package com.janeluo.tuneunseal.debug

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.janeluo.tuneunseal.plugin.PluginHostWiring
import org.json.JSONObject

/**
 * Debug-only host-call entry (D-CLI). Android has no desktop-style terminal CLI;
 * this exported receiver exists only in the debug source set so instrumentation
 * and ADB can invoke a declared plugin method:
 *
 * ```
 * adb shell am broadcast \
 *   -n com.janeluo.tuneunseal/.debug.PluginCliDebugReceiver \
 *   -a com.janeluo.tuneunseal.DEBUG_PLUGIN_CLI \
 *   --es command <name> --es stdin "" --receiver-foreground
 * ```
 *
 * An explicit component and `--receiver-foreground` are required on modern
 * Android versions for the broadcast result to be delivered. Result code is
 * `RESULT_OK` on success and `RESULT_CANCELED` on failure; the result data is
 * the JSON payload also logged under tag `PluginCliDebug`.
 *
 * Release builds do not include this receiver or its manifest entry.
 */
class PluginCliDebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val pending = goAsync()
        Thread({
            var resultCode = Activity.RESULT_CANCELED
            var payload = "{}"
            try {
                val command = intent.getStringExtra(EXTRA_COMMAND).orEmpty()
                val args = intent.getStringArrayListExtra(EXTRA_ARGS) ?: arrayListOf()
                val stdin = intent.getStringExtra(EXTRA_STDIN).orEmpty()
                val result = PluginHostWiring.get(context).manager.runCliCommand(command, args, stdin)
                val out = result.output
                payload = JSONObject()
                    .put("plugin_id", result.pluginId)
                    .put("command", result.command)
                    .put("method", result.method)
                    .put("ok", result.error == null)
                    .put("stdout", out?.stdout ?: "")
                    .put("stderr", out?.stderr ?: "")
                    .put("exit_code", out?.exitCode ?: -1)
                    .put("error", result.error ?: JSONObject.NULL)
                    .toString()
                resultCode = if (result.error == null) Activity.RESULT_OK else Activity.RESULT_CANCELED
            } catch (t: Throwable) {
                payload = JSONObject()
                    .put("ok", false)
                    .put("error", t.message ?: t.javaClass.simpleName)
                    .toString()
            } finally {
                Log.i(TAG, payload)
                pending.setResultCode(resultCode)
                pending.setResultData(payload)
                pending.finish()
            }
        }, "plugin-cli-debug").start()
    }

    companion object {
        const val ACTION = "com.janeluo.tuneunseal.DEBUG_PLUGIN_CLI"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_ARGS = "args"
        const val EXTRA_STDIN = "stdin"
        private const val TAG = "PluginCliDebug"
    }
}
