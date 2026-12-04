package com.example.data.local

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.example.performance.AppDispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object ThemeLauncherIcon {
    private val updateLock = Mutex()

    fun presetId(id: String): String =
        id.takeIf { it in MaterialThemePresets.presetIds } ?: MaterialThemePresets.DEFAULT_ID

    suspend fun update(context: Context, selectedPreset: String) = withContext(AppDispatchers.Io) {
        updateLock.withLock {
            try {
                applySelection(context, presetId(selectedPreset))
            } catch (error: RuntimeException) {
                Log.w("ThemeLauncherIcon", "Could not update the launcher icon", error)
            }
        }
    }

    private fun applySelection(context: Context, selectedPreset: String) {
        val packageManager = context.packageManager
        // The default is enabled by the manifest. Keep that default state when possible
        // and enable the new alias first on releases without atomic batch updates.
        val changes = MaterialThemePresets.presetIds
            .sortedBy { it != selectedPreset }
            .mapNotNull { id ->
                val component = ComponentName(context.packageName, "com.example.launcher.$id")
                val state = packageManager.getComponentEnabledSetting(component)
                val enabled = when (state) {
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> id == MaterialThemePresets.DEFAULT_ID
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                    else -> false
                }
                val shouldEnable = id == selectedPreset
                if (enabled == shouldEnable) null else component to when {
                    id == MaterialThemePresets.DEFAULT_ID && shouldEnable -> PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                    shouldEnable -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    else -> PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
            }
        if (changes.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 33) {
            packageManager.setComponentEnabledSettings(changes.map { (component, state) ->
                PackageManager.ComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
            })
        } else {
            for ((component, state) in changes) {
                packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
            }
        }
    }
}
