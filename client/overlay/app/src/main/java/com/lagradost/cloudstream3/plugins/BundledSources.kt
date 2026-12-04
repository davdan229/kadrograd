package com.lagradost.cloudstream3.plugins

import android.content.Context
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.DataStoreHelper
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

internal object BundledSources {
    const val repositoryUrl = "https://raw.githubusercontent.com/davdan229/kadrograd/main/repo.json"
    private const val internalName = "Kadrograd"
    private const val seeded = "extension_seeded"
    val installLock = Mutex()

    private fun preferences(context: Context) =
        context.getSharedPreferences("kadrograd_client", Context.MODE_PRIVATE)

    fun migrateHomeTypes(context: Context) {
        val settings = preferences(context)
        if (!settings.getBoolean("home_types_migrated", false)) {
            if (DataStoreHelper.homePreference.toSet() == setOf(TvType.Movie, TvType.TvSeries)) {
                DataStoreHelper.homePreference = TvType.values().filter { it != TvType.NSFW }
            }
            settings.edit().putBoolean("home_types_migrated", true).apply()
        }
    }

    data class Install(val plugin: PluginData, val previous: PluginData?)

    fun prepare(context: Context, installed: Array<PluginData>): Install? {
        migrateHomeTypes(context)
        val target = PluginManager.getPluginPath(context, internalName, repositoryUrl)
        val previous = installed.firstOrNull { it.filePath == target.absolutePath && it.internalName == internalName }
        val backup = backupOf(target)
        if (previous == null && preferences(context).getBoolean(seeded, false)) return null

        val metadata = context.assets.open("kadrograd/extension.json").bufferedReader().use { JSONObject(it.readText()) }
        val version = metadata.getInt("version")
        if (previous != null && (previous.version > version ||
                (previous.version == version && target.isFile && !backup.isFile))) {
            finish(context, target)
            return null
        }

        val digest = metadata.getString("sha256")
        val url = metadata.getString("url")
        require(Regex("[a-f0-9]{64}").matches(digest))
        val payload = context.assets.open("kadrograd/Kadrograd.cs3").use { it.readBytes() }
        require(payload.size in 1..10_000_000)
        require(hash(payload) == digest) { "Bundled extension checksum mismatch" }
        if (target.isFile && !backup.isFile) {
            writeAtomically(backup) { output -> target.inputStream().use { it.copyTo(output) } }
        }
        writeAtomically(target) { it.write(payload) }
        return Install(PluginData(internalName, url, true, target.absolutePath, version), previous)
    }

    fun finish(context: Context, target: File) {
        backupOf(target).delete()
        preferences(context).edit().putBoolean(seeded, true).apply()
    }

    fun rollback(target: File) {
        val backup = backupOf(target)
        if (backup.isFile) {
            require(backup.renameTo(target)) { "Cannot restore the previous extension" }
        } else {
            require(!target.exists() || target.delete()) { "Cannot remove the failed extension" }
        }
    }

    private fun backupOf(target: File) = File(target.parentFile, ".${target.name}.bundled-backup")

    private fun hash(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun writeAtomically(target: File, write: (FileOutputStream) -> Unit) {
        val directory = requireNotNull(target.parentFile)
        require(directory.isDirectory || directory.mkdirs()) { "Cannot create extension directory" }
        val temporary = File.createTempFile("extension-", ".part", directory)
        try {
            FileOutputStream(temporary).use { output ->
                write(output)
                output.fd.sync()
            }
            require(temporary.renameTo(target)) { "Cannot install bundled extension" }
        } finally {
            temporary.delete()
        }
    }
}
