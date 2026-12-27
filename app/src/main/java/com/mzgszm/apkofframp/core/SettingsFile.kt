@file:OptIn(ExperimentalSerializationApi::class)

package com.mzgszm.apkofframp.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Says what is wrong with a settings file. The app shows this text, so it never quotes the file: there can be a password in it. */
class SettingsFileException(message: String) : Exception(message)

/** The app settings. The names match [com.mzgszm.apkofframp.data.Settings]. One that a file does not have is left as it is. */
@Serializable
data class FileSettings(
    val sweepMinutes: Int? = null,
    val settleSeconds: Int? = null,
    val wifiOnly: Boolean? = null,
    val chargingOnly: Boolean? = null,
    val defaultKeep: Int? = null,
    val instantMode: Boolean? = null,
    val showSystemApps: Boolean? = null,
    val theme: String? = null,
    val dynamicColor: Boolean? = null,
)

@Serializable
data class FileDestination(
    /** Only means something inside this file. [FileApp.destination] points at it. */
    val id: Int,
    val name: String,
    val baseUrl: String,
    val maxRequestMiB: Int = 32,
    val isDefault: Boolean = false,
    /** It has a password, whether or not that is in this file. */
    val needsPassword: Boolean = false,
    val password: String? = null,
) {
    override fun toString() = "FileDestination($id, $name, $baseUrl)"
}

@Serializable
data class FileApp(
    val packageName: String,
    val name: String,
    val enabled: Boolean = true,
    /** Null means the default destination. */
    val destination: Int? = null,
    /** Null means a folder named after the package. */
    val folder: String? = null,
    /** Null means the default in the app settings. */
    val keepVersions: Int? = null,
    /** What was uploaded last, so the phone that imports this does not upload it again. */
    val lastVersionCode: Long? = null,
    val lastVersionName: String? = null,
    /** Null when [lastVersionCode] is only a baseline. */
    val lastUploadTime: Long? = null,
    val uploadFirstVersion: Boolean = true,
)

/**
 * Everything the user set up, as readable JSON. [parse] checks a file completely, so nothing on the phone changes
 * for one that turns out to be broken halfway. Files can come from anywhere, so nothing in them is trusted.
 */
@Serializable
data class SettingsFile(
    val app: String = APP,
    val format: Int = FORMAT,
    val exported: String? = null,
    val exportedBy: String? = null,
    val settings: FileSettings = FileSettings(),
    val destinations: List<FileDestination> = emptyList(),
    val apps: List<FileApp> = emptyList(),
) {
    fun encode(): String = json.encodeToString(this) + "\n"

    /** This file with addresses and folders cleaned up, or an exception that says what is wrong with it. */
    private fun checked(): SettingsFile {
        settings.sweepMinutes.within(15..MAX_SWEEP_MINUTES, "The sweep interval")
        settings.settleSeconds.within(5..600, "The settle delay")
        settings.defaultKeep.within(Naming.KEEP_ALL..MAX_KEEP, "Default versions kept")

        val ids = destinations.map { it.id }.toSet()
        if (ids.size != destinations.size) fail("Two destinations have the same id.")
        if (destinations.isNotEmpty() && destinations.count { it.isDefault } != 1) fail("Exactly one destination has to be the default.")
        val cleanDestinations = destinations.mapIndexed { i, d ->
            val what = "Destination ${i + 1}"
            d.maxRequestMiB.within(1..99_999, "The maximum request size of destination ${i + 1}")
            val remote = try {
                RemoteConfig(d.baseUrl, d.password, RemoteConfig.mib(d.maxRequestMiB))
            } catch (e: IllegalArgumentException) {
                fail("$what: ${e.message}")
            }
            // Without any user name or password typed into the address, the same as when it is entered by hand.
            d.copy(name = d.name.take(MAX_NAME).ifBlank { "Default" }, baseUrl = remote.baseUrl(), password = d.password?.ifEmpty { null })
        }

        if (apps.distinctBy { it.packageName }.size != apps.size) fail("An app is in the file twice.")
        val cleanApps = apps.mapIndexed { i, a ->
            val what = "App ${i + 1}"
            if (!Naming.isValidPackage(a.packageName)) fail("$what has no valid package ID.")
            if (a.destination != null && a.destination !in ids) fail("$what points at a destination that is not in the file.")
            if (a.lastVersionCode != null && a.lastVersionCode < 0) fail("$what has a version code below 0.")
            a.keepVersions.within(Naming.KEEP_ALL..MAX_KEEP, "Versions kept of app ${i + 1}")
            val folder = try {
                Naming.cleanFolder(a.folder)
            } catch (e: IllegalArgumentException) {
                fail("$what: ${e.message}")
            }
            a.copy(name = a.name.take(MAX_NAME), folder = folder, lastVersionName = a.lastVersionName?.take(MAX_NAME))
        }
        return copy(destinations = cleanDestinations, apps = cleanApps)
    }

    @Serializable
    private data class Head(val app: String? = null, val format: Int? = null)

    companion object {
        private const val APP = "APK Offramp"

        /** Goes up when an older Offramp would read a new file wrong. A new optional field does not need that. */
        private const val FORMAT = 1

        /** Far more than any real file. Keeps a wrong pick, such as a video, out of memory. */
        const val MAX_BYTES = 2 * 1024 * 1024
        private const val MAX_NAME = 200
        private const val MAX_KEEP = 10_000
        private const val MAX_SWEEP_MINUTES = 7 * 24 * 60

        private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

        private fun fail(message: String): Nothing = throw SettingsFileException(message)

        private fun Int?.within(range: IntRange, what: String) {
            if (this != null && this !in range) fail("$what has to be between ${range.first} and ${range.last}.")
        }

        fun parse(text: String): SettingsFile {
            // Some editors on Windows put this mark at the start.
            val body = text.removePrefix("\uFEFF")
            val file = try {
                // Read on its own first, since a newer format may not fit the rest.
                val head = json.decodeFromString<Head>(body)
                if (head.app != APP || head.format == null || head.format < 1) fail("This is not an APK Offramp settings file.")
                if (head.format > FORMAT) fail("This file is from a newer Offramp. Update Offramp on this phone, then import it.")
                json.decodeFromString<SettingsFile>(body)
            } catch (e: SerializationException) {
                // Its message quotes the text around the mistake, so it is left out here.
                fail("This is not an APK Offramp settings file, or it is damaged.")
            }
            return file.checked()
        }
    }
}
