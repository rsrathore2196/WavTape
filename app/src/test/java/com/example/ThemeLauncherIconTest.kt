package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.AdaptiveIconDrawable
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.MaterialThemePresets
import com.example.data.local.ThemeLauncherIcon
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34], application = Application::class)
class ThemeLauncherIconTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val packageManager get() = context.packageManager
    private fun component(id: String) = ComponentName(context.packageName, "com.example.launcher.$id")

    @Test fun onlyTheSelectedAliasAppearsAndEveryIconTargetsMainActivity() = runBlocking {
        val presets = MaterialThemePresets.all(dark = true)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        fun launcherActivities() = packageManager.queryIntentActivities(launcher, 0).map { it.activityInfo.name }
        assertEquals(listOf(component(MaterialThemePresets.DEFAULT_ID).className), launcherActivities())
        val icons = presets.map { preset ->
            val alias = component(preset.id)
            val activity = packageManager.getActivityInfo(alias, PackageManager.MATCH_DISABLED_COMPONENTS)
            assertEquals(MainActivity::class.java.name, activity.targetActivity)
            assertNotEquals(0, activity.icon)
            assertTrue(context.getDrawable(activity.icon) is AdaptiveIconDrawable)
            ThemeLauncherIcon.update(context, preset.id)
            assertEquals(listOf(alias.className), launcherActivities())
            activity.icon
        }
        assertEquals(presets.size, icons.toSet().size)

        ThemeLauncherIcon.update(context, "custom")
        assertEquals(listOf(component(MaterialThemePresets.DEFAULT_ID).className), launcherActivities())
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            packageManager.getComponentEnabledSetting(ComponentName(context, MainActivity::class.java)))
    }
}
