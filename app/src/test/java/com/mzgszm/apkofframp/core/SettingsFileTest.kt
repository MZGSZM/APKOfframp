package com.mzgszm.apkofframp.core

import com.mzgszm.apkofframp.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

class SettingsFileTest {
    private val secret = "hünter\"2\\"

    private val full = SettingsFile(
        exported = "2026-12-27",
        exportedBy = "1.2.0-rc2",
        settings = FileSettings(60, 15, false, true, Naming.KEEP_ALL, true, true, "DARK", false),
        destinations = listOf(
            FileDestination(1, "Home", "https://files.example.com/apks/", 64, isDefault = true, needsPassword = true, password = secret),
            FileDestination(2, "Backup ü", "https://b.example.com:8443/a%20b/"),
        ),
        apps = listOf(
            FileApp("com.example.one", "One", lastVersionCode = 5_000_000_000, lastVersionName = "5.0", lastUploadTime = 1_766_786_400_000),
            FileApp("com.example.two", "Two \"quoted\"", enabled = false, destination = 2, folder = "games/two", keepVersions = 0, uploadFirstVersion = false),
        ),
    )

    private fun problem(text: String): String = assertThrows(SettingsFileException::class.java) { SettingsFile.parse(text) }.message!!
    private fun problem(file: SettingsFile) = problem(file.encode())

    @Test fun roundTrip() {
        assertEquals(full, SettingsFile.parse(full.encode()))
        assertEquals(SettingsFile(), SettingsFile.parse(SettingsFile().encode()))
        // Saved again by an editor on Windows.
        assertEquals(full, SettingsFile.parse("\uFEFF" + full.encode().replace("\n", "\r\n")))
    }

    @Test fun withoutPasswordsTheFileOnlySaysThatOneIsNeeded() {
        val text = full.copy(destinations = full.destinations.map { it.copy(password = null) }).encode()
        assertFalse(text, "\"password\"" in text)
        assertTrue(text, "\"needsPassword\": true" in text)
    }

    @Test fun everySettingIsInTheFile() {
        // A new setting that is not added to FileSettings would get lost on the way to another phone.
        fun names(c: Class<*>) = c.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(names(Settings::class.java), names(FileSettings::class.java))
    }

    @Test fun aFileFromALaterVersionWithTheSameFormatStillWorks() {
        val text = full.encode().replaceFirst("{", "{ \"somethingNew\": {\"a\": [1, 2]},")
        assertEquals(full, SettingsFile.parse(text))
        assertEquals(FileSettings(), SettingsFile.parse("""{"app": "APK Offramp", "format": 1}""").settings)
    }

    @Test fun otherFilesAreRefused() {
        for (text in listOf("", "hello", "[]", "{}", "null", "{\"app\": \"Another\", \"format\": 1}", "{\"app\": \"APK Offramp\"}", "\u0000\u0001PK")) {
            assertTrue(text, "not an APK Offramp settings file" in problem(text))
        }
        assertTrue("newer Offramp" in problem("""{"app": "APK Offramp", "format": 2, "destinations": "changed"}"""))
    }

    @Test fun aDamagedFileIsRefusedWithoutQuotingIt() {
        val text = full.encode()
        // Cut off or broken at every place, including right behind the password.
        for (i in 1 until text.trimEnd().length) {
            for (broken in listOf(text.take(i), text.take(i) + "\u0001" + text.drop(i))) {
                val e = runCatching { SettingsFile.parse(broken) }.exceptionOrNull() ?: continue
                assertTrue("$i: $e", e is SettingsFileException)
                assertFalse("$i: ${e.message}", "nter" in e.message!!)
                assertEquals("the cause would carry the text along", null, e.cause)
            }
        }
        for (i in 1 until text.trimEnd().length) assertThrows(SettingsFileException::class.java) { SettingsFile.parse(text.take(i)) }
    }

    @Test fun badValuesAreRefused() {
        fun dest(change: (FileDestination) -> FileDestination) = problem(full.copy(destinations = full.destinations.mapIndexed { i, d -> if (i == 0) change(d) else d }))
        fun app(change: (FileApp) -> FileApp) = problem(full.copy(apps = full.apps.mapIndexed { i, a -> if (i == 1) change(a) else a }))

        assertTrue("plain HTTP" in dest { it.copy(baseUrl = "http://files.example.com/") })
        assertTrue("Destination 1: Not a valid" in dest { it.copy(baseUrl = "javascript:alert(1)") })
        assertTrue("Destination 1: Not a valid" in dest { it.copy(baseUrl = "") })
        val control = dest { it.copy(password = "a\r\nX-Evil: $secret") }
        assertTrue(control, "control character" in control && "Evil" !in control)
        assertTrue("request size" in dest { it.copy(maxRequestMiB = 0) })
        assertTrue("same id" in dest { it.copy(id = 2) })
        assertTrue("default" in dest { it.copy(isDefault = false) })
        assertTrue("default" in problem(full.copy(destinations = full.destinations.map { it.copy(isDefault = true) })))

        assertTrue("App 2 has no valid package ID" in app { it.copy(packageName = "../../etc") })
        assertTrue("twice" in app { it.copy(packageName = "com.example.one") })
        assertTrue("App 2: Folder cannot" in app { it.copy(folder = "a/../../b") })
        assertTrue("not in the file" in app { it.copy(destination = 3) })
        assertTrue("Versions kept" in app { it.copy(keepVersions = -2) })
        assertTrue("version code" in app { it.copy(lastVersionCode = -1) })

        assertTrue("sweep interval" in problem(full.copy(settings = FileSettings(sweepMinutes = 0))))
        assertTrue("settle delay" in problem(full.copy(settings = FileSettings(settleSeconds = Int.MAX_VALUE))))
        assertTrue("versions kept" in problem(full.copy(settings = FileSettings(defaultKeep = -5))))
    }

    @Test fun addressesAndFoldersAreCleanedUp() {
        val file = SettingsFile.parse(
            full.copy(
                destinations = listOf(FileDestination(7, " ", "https://user:hunter@Files.Example.com/apks?pw=hunter#x", isDefault = true, password = "")),
                apps = listOf(FileApp("com.example.one", "x".repeat(5000), destination = 7, folder = " /games/one/ ")),
            ).encode()
        )
        val d = file.destinations.single()
        assertEquals("https://files.example.com/apks/", d.baseUrl)
        assertEquals("Default", d.name)
        assertEquals("an empty password is none", null, d.password)
        assertEquals("games/one", file.apps.single().folder)
        assertEquals(200, file.apps.single().name.length)
    }

    @Test fun printingAFileNeverShowsThePassword() = assertFalse("nter" in full.toString())
}
