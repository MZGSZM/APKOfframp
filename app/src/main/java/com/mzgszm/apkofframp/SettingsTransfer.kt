package com.mzgszm.apkofframp

import android.net.Uri
import androidx.room.withTransaction
import com.mzgszm.apkofframp.core.FileApp
import com.mzgszm.apkofframp.core.FileDestination
import com.mzgszm.apkofframp.core.FileSettings
import com.mzgszm.apkofframp.core.RemoteConfig
import com.mzgszm.apkofframp.core.SettingsFile
import com.mzgszm.apkofframp.core.SettingsFileException
import com.mzgszm.apkofframp.data.AppEntity
import com.mzgszm.apkofframp.data.DestinationEntity
import com.mzgszm.apkofframp.data.ThemeMode
import com.mzgszm.apkofframp.data.WAITS_FOR_PASSWORD
import com.mzgszm.apkofframp.data.waitsForPassword
import com.mzgszm.apkofframp.system.SettingsDocument
import com.mzgszm.apkofframp.work.InstantModeService
import com.mzgszm.apkofframp.work.Work
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** A destination from a file. [existing] is the one on this phone with the same address, which it updates. */
data class PlannedDestination(val from: FileDestination, val existing: DestinationEntity?) {
    /** It has a password, and neither the file nor the phone knows it. */
    val asksForPassword get() = from.needsPassword && from.password == null && existing?.passwordEnc == null
}

/** What importing a file would do, to show before anything changes. */
data class ImportPlan(val file: SettingsFile, val destinations: List<PlannedDestination>, val knownApps: Set<String>)

/** What an import did. [SettingsTransfer.start] needs it to begin the uploads. */
class Imported(
    val destinations: Int,
    val newApps: List<String>,
    /** Apps that were on the phone already, with the folder each uploaded to until now. */
    val knownApps: Map<String, String?>,
    /** Destinations whose password came with the import, so apps that waited for it can go on. */
    val unlocked: List<Long>,
    val waiting: List<String>,
) {
    fun summary(): String = buildString {
        append("Imported the app settings, ${count(destinations, "destination")} and ${count(newApps.size + knownApps.size, "app")}.")
        for (name in waiting) append("\n\n$name still needs its password. Tap it in Settings to add it.")
        append("\n\nNotifications and the battery exemption belong to each phone. Check both in Settings.")
    }
}

fun count(n: Int, what: String) = if (n == 1) "1 $what" else "$n ${what}s"

/** Saves everything the user set up to a [SettingsFile], and sets this phone up from one. */
class SettingsTransfer(private val g: Graph) {
    private val dao get() = g.dao

    fun fileName(withPasswords: Boolean): String =
        "apkofframp-settings-" + (if (withPasswords) "with-passwords-" else "") + "${LocalDate.now()}.json"

    suspend fun exportTo(uri: Uri, withPasswords: Boolean) {
        val text = export(withPasswords).encode()
        // Read back the way the other phone will. A problem is better found here than there.
        SettingsFile.parse(text)
        withContext(Dispatchers.IO) { SettingsDocument.write(g.app, uri, text) }
    }

    suspend fun readFrom(uri: Uri): SettingsFile =
        SettingsFile.parse(withContext(Dispatchers.IO) { SettingsDocument.read(g.app, uri) })

    suspend fun export(withPasswords: Boolean): SettingsFile {
        val (destinations, apps) = g.db.withTransaction { dao.destinations() to dao.apps() }
        val ids = destinations.withIndex().associate { (i, d) -> d.id to i + 1 }
        val s = g.settings.current()
        return SettingsFile(
            exported = LocalDate.now().toString(),
            exportedBy = BuildConfig.VERSION_NAME,
            settings = FileSettings(
                sweepMinutes = s.sweepMinutes, settleSeconds = s.settleSeconds, wifiOnly = s.wifiOnly, chargingOnly = s.chargingOnly,
                defaultKeep = s.defaultKeep, instantMode = s.instantMode, showSystemApps = s.showSystemApps,
                theme = s.theme.name, dynamicColor = s.dynamicColor,
            ),
            destinations = destinations.map { d ->
                FileDestination(
                    id = ids.getValue(d.id), name = d.name, baseUrl = d.baseUrl, maxRequestMiB = d.maxRequestMiB, isDefault = d.isDefault,
                    needsPassword = d.passwordEnc != null || d.waitsForPassword,
                    password = if (withPasswords) d.passwordEnc?.let { decrypt(d.name, it) } else null,
                )
            },
            apps = apps.map { a ->
                FileApp(
                    packageName = a.packageName, name = a.displayName, enabled = a.enabled,
                    destination = a.destinationId?.let { ids[it] }, folder = a.pathOverride, keepVersions = a.keepVersions,
                    lastVersionCode = a.lastVersionCode, lastVersionName = a.lastVersionName, lastUploadTime = a.lastUploadTime,
                    uploadFirstVersion = a.uploadOnAppear,
                )
            },
        )
    }

    /** A password that cannot be read stops the export. A file that quietly lacks one would only be noticed on the new phone. */
    private fun decrypt(name: String, enc: String): String =
        g.secrets.decrypt(enc) ?: throw SettingsFileException("The password of $name cannot be read on this phone any more. Enter it again in Settings, then export.")

    /**
     * Pairs the file's destinations with the ones on this phone, by address. Never by name alone: a stored password
     * stays with its destination, and a file with another address under the same name would get it sent there.
     */
    suspend fun plan(file: SettingsFile): ImportPlan {
        val free = dao.destinations().toMutableList()
        val pairs = HashMap<Int, DestinationEntity>()
        // Two accounts on one server have the same address, so the ones that also match by name go first.
        for (byName in listOf(true, false)) {
            for (d in file.destinations) {
                if (d.id in pairs) continue
                val match = free.firstOrNull { it.baseUrl == d.baseUrl && (!byName || it.name == d.name) } ?: continue
                pairs[d.id] = match
                free.remove(match)
            }
        }
        return ImportPlan(file, file.destinations.map { PlannedDestination(it, pairs[it.id]) }, dao.apps().map { it.packageName }.toSet())
    }

    /**
     * Applies a file. It wins over what the phone has, and nothing that is only on the phone gets removed.
     * [typed] are passwords the user entered, by [FileDestination.id]. Call [start] afterwards.
     */
    suspend fun import(file: SettingsFile, typed: Map<Int, String> = emptyMap()): Imported {
        // Everything that can fail comes before the first change.
        val secrets = file.destinations.mapNotNull { d ->
            val password = typed[d.id]?.ifEmpty { null } ?: d.password ?: return@mapNotNull null
            RemoteConfig(d.baseUrl, password, RemoteConfig.mib(d.maxRequestMiB))
            d.id to g.secrets.encrypt(password)
        }.toMap()
        val labels = withContext(Dispatchers.IO) { file.apps.associate { it.packageName to (g.installed.snapshot(it.packageName)?.label ?: it.name) } }
        val places = dao.apps().associate { it.packageName to g.repo.place(it) }

        val ids = HashMap<Int, Long>()
        val waiting = mutableListOf<String>()
        g.db.withTransaction {
            // The default goes last, since saving any destination can make it the default when there is no other.
            for (p in plan(file).destinations.sortedBy { it.from.isDefault }) {
                val row = merge(p, secrets[p.from.id])
                if (row.waitsForPassword) waiting += row.name
                ids[p.from.id] = dao.saveDestination(row)
            }
            for (a in file.apps) {
                val destinationId = a.destination?.let { ids.getValue(it) }
                if (dao.app(a.packageName) != null) {
                    // What this phone uploaded last stays: it knows that better than the file does.
                    dao.setAppSettings(a.packageName, destinationId, a.folder, a.keepVersions)
                    dao.setEnabled(a.packageName, a.enabled)
                } else {
                    dao.upsertApp(
                        AppEntity(
                            packageName = a.packageName, displayName = labels.getValue(a.packageName).ifBlank { a.packageName }, enabled = a.enabled,
                            destinationId = destinationId, pathOverride = a.folder, keepVersions = a.keepVersions,
                            lastVersionCode = a.lastVersionCode, lastVersionName = a.lastVersionName, lastUploadTime = a.lastUploadTime,
                            uploadOnAppear = a.uploadFirstVersion,
                        )
                    )
                }
            }
        }
        g.settings.update { now ->
            val s = file.settings
            now.copy(
                sweepMinutes = s.sweepMinutes ?: now.sweepMinutes, settleSeconds = s.settleSeconds ?: now.settleSeconds,
                wifiOnly = s.wifiOnly ?: now.wifiOnly, chargingOnly = s.chargingOnly ?: now.chargingOnly,
                defaultKeep = s.defaultKeep ?: now.defaultKeep, instantMode = s.instantMode ?: now.instantMode,
                showSystemApps = s.showSystemApps ?: now.showSystemApps,
                theme = ThemeMode.entries.firstOrNull { it.name == s.theme } ?: now.theme, dynamicColor = s.dynamicColor ?: now.dynamicColor,
            )
        }
        val (known, new) = file.apps.map { it.packageName }.partition { it in places }
        return Imported(file.destinations.size, new, known.associateWith { places[it] }, secrets.keys.map { ids.getValue(it) }, waiting.sorted())
    }

    private fun merge(p: PlannedDestination, newPassword: String?): DestinationEntity {
        val old = p.existing ?: DestinationEntity(name = "", baseUrl = "")
        val password = newPassword ?: old.passwordEnc
        val waits = password == null && p.from.needsPassword
        // A refused login is still refused, unless there is a new password or it only waited for one.
        val refused = old.authFailed && newPassword == null && !old.waitsForPassword
        return old.copy(
            name = p.from.name, baseUrl = p.from.baseUrl, maxRequestMiB = p.from.maxRequestMiB, isDefault = p.from.isDefault,
            passwordEnc = password, authFailed = waits || refused,
            authRetryAt = when { waits -> WAITS_FOR_PASSWORD; refused -> old.authRetryAt; else -> null },
        )
    }

    /** Puts the imported settings to work: the schedule, instant mode, and the uploads that are due now. */
    suspend fun start(done: Imported) {
        val s = g.settings.current()
        Work.schedulePeriodic(g.app, s.sweepMinutes)
        if (s.instantMode) InstantModeService.start(g.app) else InstantModeService.stop(g.app)
        g.repo.applyNetworkSettings()
        for ((pkg, place) in done.knownApps) {
            g.repo.afterSettingsChange(pkg, place)
            g.repo.setEnabled(pkg, dao.app(pkg)?.enabled ?: continue)
        }
        for (id in done.unlocked) g.repo.resumeAppsOn(id)
        for (pkg in done.newApps) g.repo.check(pkg)
    }
}
