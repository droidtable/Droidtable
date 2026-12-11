// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.AssetSource
import java.io.FileNotFoundException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AboutTest {
    private class FakeAssets(private val files: Map<String, String>) : AssetSource {
        override fun open(path: String): InputStream =
            files[path]?.byteInputStream() ?: throw FileNotFoundException(path)

        override fun list(path: String): List<String> =
            files.keys.filter { it.startsWith("$path/") }.map { it.removePrefix("$path/").substringBefore('/') }.distinct()
    }

    private val lic = "droidtable-engine/licenses"
    private val full = FakeAssets(
        mapOf(
            "droidtable-engine/manifest.json" to """{"engineVersion":"5.6.2-dd.51","darktablePackageVersion":"5.6.2+12~gdddf6ace04"}""",
            "droidtable-engine/SOURCES.md" to "# Corresponding source",
            "$lic/droidtable/COPYING" to "GNU GENERAL PUBLIC LICENSE",
            "$lic/darktable/LICENSE" to "GNU GENERAL PUBLIC LICENSE",
            "$lic/lensfun-database.txt" to "CC BY-SA 3.0",
            "$lic/dependencies/zlib/copyright" to "zlib",
            "$lic/dependencies/glib/copyright" to "LGPL",
            "$lic/android-ndk/NOTICE.toolchain" to "LLVM",
            "about/Apache-2.0.txt" to "Apache License",
            "about/CC0-1.0.txt" to "CC0",
        ),
    )

    @Test
    fun listsTheAppTheEngineAndItsDependenciesWithTheirLicenseTexts() {
        val info = AboutLoader.load(full, "1.0")
        assertEquals("1.0", info.appVersion)
        assertEquals("https://droidtable.org", AboutLoader.WEBSITE)
        assertEquals("5.6.2-dd.51", info.engineVersion)
        assertEquals("5.6.2+12~gdddf6ace04", info.darktableVersion)
        assertEquals("droidtable-engine/SOURCES.md", info.sourcesPath)
        assertEquals(
            listOf(
                "Droidtable", "darktable 5.6.2+12~gdddf6ace04", "Lensfun lens database", "glib", "zlib",
                "Android NDK runtime (LLVM libc++, OpenMP)", "AndroidX, Jetpack Compose, Kotlin, kotlinx.coroutines",
                "Droidtable icons and branding",
            ),
            info.components.map { it.name },
        )
        assertEquals(
            listOf("GPL-3.0-or-later", "GPL-3.0-or-later", "CC BY-SA 3.0", "", "", "", "Apache-2.0", "CC0-1.0"),
            info.components.map { it.license },
        )
        assertEquals("$lic/dependencies/glib/copyright", info.components[3].textPath)
        info.components.forEach { assertEquals(true, AboutLoader.text(full, it.textPath)?.isNotEmpty()) }
    }

    @Test
    fun withoutTheEngineAssetsOnlyTheAppsOwnTextsRemain() {
        val info = AboutLoader.load(FakeAssets(mapOf("about/Apache-2.0.txt" to "Apache License")), "1.0")
        assertNull(info.engineVersion)
        assertNull(info.darktableVersion)
        assertNull(info.sourcesPath)
        assertEquals(listOf("AndroidX, Jetpack Compose, Kotlin, kotlinx.coroutines"), info.components.map { it.name })
        assertNull(AboutLoader.text(FakeAssets(emptyMap()), "missing"))
    }

    @Test
    fun aBrokenManifestKeepsTheLicenseList() {
        val info = AboutLoader.load(
            FakeAssets(mapOf("droidtable-engine/manifest.json" to "{not json", "$lic/darktable/LICENSE" to "GPL")), "2.0",
        )
        assertNull(info.engineVersion)
        assertEquals(listOf("darktable"), info.components.map { it.name })
    }
}
