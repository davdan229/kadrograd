package com.lagradost.cloudstream3

import androidx.test.platform.app.InstrumentationRegistry
import com.lagradost.cloudstream3.plugins.BundledSources
import com.lagradost.cloudstream3.plugins.PluginManager
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

class UpgradeStateTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences get() = context.getSharedPreferences("kadrograd_upgrade_check", 0)
    private val file get() = context.getFileStreamPath("kadrograd-upgrade-check.txt")

    @Test fun markBeforeUpgrade() = runBlocking<Unit> {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        val plugin = loadInstalledExtension()
        val installed = File(plugin.filePath)
        assertTrue(installed.isFile)
        assertEquals(bundledMetadata().getInt("version"), plugin.version)
        assertTrue(preferences.edit().putLong("version", version).putInt("uid", context.applicationInfo.uid)
            .putInt("pluginVersion", plugin.version).putString("pluginPath", plugin.filePath)
            .putString("pluginHash", hash(installed))
            .putString("value", "preserved").commit())
        file.writeText("retained download metadata")
    }

    @Test fun assertAfterUpgrade() = runBlocking<Unit> {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        assertTrue("Expected a newer app version", version > preferences.getLong("version", Long.MAX_VALUE))
        assertEquals(preferences.getInt("uid", -1), context.applicationInfo.uid)
        assertEquals("preserved", preferences.getString("value", null))
        assertEquals("retained download metadata", file.readText())

        val plugin = loadInstalledExtension()
        val installed = File(plugin.filePath)
        val bundled = bundledMetadata()
        assertEquals(preferences.getString("pluginPath", null), plugin.filePath)
        assertTrue("Expected a newer bundled extension", plugin.version > preferences.getInt("pluginVersion", Int.MAX_VALUE))
        assertEquals(bundled.getInt("version"), plugin.version)
        val digest = hash(installed)
        assertEquals(bundled.getString("sha256"), digest)
        assertNotEquals(preferences.getString("pluginHash", null), digest)
        assertNull(BundledSources.prepare(context, arrayOf(plugin.copy(version = plugin.version + 1))))
        assertNull(BundledSources.prepare(context, emptyArray()))
        assertEquals(digest, hash(installed))

        preferences.edit().clear().commit()
        file.delete()
    }

    @OptIn(InternalAPI::class)
    private suspend fun loadInstalledExtension() = withTimeout(30_000) {
        PluginManager.___DO_NOT_CALL_FROM_A_PLUGIN_loadAllOnlinePlugins(context)
        val path = PluginManager.getPluginPath(context, "Kadrograd", BundledSources.repositoryUrl)
        PluginManager.getPluginsOnline().single { it.filePath == path.absolutePath }
    }

    private fun bundledMetadata() =
        context.assets.open("kadrograd/extension.json").bufferedReader().use { JSONObject(it.readText()) }

    private fun hash(file: File) =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}
