// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.nio.file.Files

class EngineResourcesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var assetDir: File
    private lateinit var libDir: File
    private lateinit var root: File

    private val assets = object : AssetSource {
        override fun open(path: String): InputStream = File(assetDir, path).inputStream()
        override fun list(path: String): List<String> = File(assetDir, path).list()?.sorted() ?: emptyList()
    }

    @Before
    fun setUp() {
        assetDir = temp.newFolder("assets")
        libDir = temp.newFolder("lib")
        root = File(temp.root, "files")
        val link = File(temp.root, "probe").toPath()
        val supported = try {
            Files.createSymbolicLink(link, libDir.toPath()); true
        } catch (e: Exception) {
            false
        }
        assumeTrue("Symbolic links are not available here", supported)
        writeEngine(version = "1.0", sha = "a".repeat(64))
    }

    private fun writeEngine(version: String, sha: String, abi: String = "arm64-v8a") {
        val engine = File(assetDir, "darkdroid-engine").also { it.deleteRecursively(); it.mkdirs() }
        for (name in listOf("libexposure.so", "libdd_format_png.so")) File(libDir, name).writeText("elf")
        File(engine, "layout.json").writeText(
            """{"layoutVersion":1,"engineVersion":"$version","packageSha256":"$sha","abi":"$abi",
            "iopModules":[{"link":"libexposure.so","library":"libexposure.so"}],
            "formatModules":[{"link":"libpng.so","library":"libdd_format_png.so"}],
            "requiredResources":["darktable/darktablerc","darktable/rawspeed/cameras.xml"]}""",
        )
        File(engine, "share/darktable/rawspeed").mkdirs()
        File(engine, "share/darktable/darktablerc").writeText("rc")
        File(engine, "share/darktable/rawspeed/cameras.xml").writeText("<x/>")
        File(engine, "share/lensfun/version_1").mkdirs()
        File(engine, "share/lensfun/version_1/db.xml").writeText("<lensdb/>")
    }

    private fun resources(abis: List<String> = listOf("arm64-v8a")) = EngineResources(assets, libDir, root, abis)

    private fun failure(block: () -> Unit): EngineStartupException {
        try {
            block()
        } catch (e: EngineStartupException) {
            return e
        }
        fail("Expected EngineStartupException")
        throw IllegalStateException()
    }

    @Test
    fun buildsTheTreeDarktableExpects() {
        val directories = resources().prepare()
        assertTrue(File(directories.resourceDirectory, "darktablerc").isFile)
        assertTrue(File(directories.resourceDirectory.parentFile, "lensfun/version_1/db.xml").isFile)
        assertTrue(File(directories.moduleDirectory, "plugins/libexposure.so").isFile)
        // The format plugin keeps the name darktable looks for; the library has a unique name.
        assertEquals(
            File(libDir, "libdd_format_png.so").canonicalFile,
            File(directories.moduleDirectory, "plugins/imageio/format/libpng.so").canonicalFile,
        )
    }

    @Test
    fun reusesAnUpToDateExtractionAndReplacesOldVersions() {
        val first = resources().prepare()
        File(first.resourceDirectory, "marker").writeText("kept")
        assertEquals(first, resources().prepare())
        assertTrue(File(first.resourceDirectory, "marker").isFile)

        writeEngine(version = "2.0", sha = "b".repeat(64))
        val second = resources().prepare()
        assertFalse(first.resourceDirectory.exists())
        assertTrue(second.resourceDirectory.isDirectory)
        assertEquals(1, root.listFiles()!!.count { it.name.startsWith("engine-") })
    }

    @Test
    fun discardsAHalfFinishedExtraction() {
        resources().prepare()
        val engineDir = root.listFiles()!!.single { it.name.startsWith("engine-") }
        File(engineDir, ".ready").delete()
        File(engineDir, "share/darktable/darktablerc").delete()
        assertTrue(File(resources().prepare().resourceDirectory, "darktablerc").isFile)
    }

    @Test
    fun reportsMissingLibrariesWithAnAction() {
        File(libDir, "libexposure.so").delete()
        val error = failure { resources().prepare() }
        val diagnostic = error.diagnostics.single()
        assertEquals("library-missing", diagnostic.code)
        assertTrue(diagnostic.message.contains("extractNativeLibs"))
    }

    @Test
    fun reportsAnUnsupportedAbi() {
        val error = failure { resources(listOf("x86_64")).prepare() }
        assertEquals("abi", error.diagnostics.single().code)
    }

    @Test
    fun reportsMissingResourcesAndDropsTheDamagedExtraction() {
        File(assetDir, "darkdroid-engine/share/darktable/rawspeed/cameras.xml").delete()
        val error = failure { resources().prepare() }
        assertEquals("resource-missing", error.diagnostics.single().code)
        assertTrue(error.diagnostics.single().message.contains("cameras.xml"))
        assertEquals(0, root.listFiles()!!.count { it.name.startsWith("engine-") })
    }

    @Test
    fun reportsAMissingOrFutureLayout() {
        File(assetDir, "darkdroid-engine/layout.json").delete()
        assertEquals("layout-missing", failure { resources().prepare() }.diagnostics.single().code)
        writeEngine("1.0", "a".repeat(64))
        File(assetDir, "darkdroid-engine/layout.json").let { it.writeText(it.readText().replace("\"layoutVersion\":1", "\"layoutVersion\":2")) }
        assertEquals("layout-version", failure { resources().prepare() }.diagnostics.single().code)
    }

    @Test
    fun relinksModulesWhenTheNativeLibraryDirectoryChanges() {
        val first = resources().prepare()
        File(first.resourceDirectory, "marker").writeText("kept")
        val moved = temp.newFolder("lib2")
        File(libDir, "libexposure.so").copyTo(File(moved, "libexposure.so"))
        File(libDir, "libdd_format_png.so").copyTo(File(moved, "libdd_format_png.so"))
        val second = EngineResources(assets, moved, root, listOf("arm64-v8a")).prepare()
        assertTrue(File(second.resourceDirectory, "marker").isFile)
        assertEquals(
            File(moved, "libexposure.so").canonicalFile,
            File(second.moduleDirectory, "plugins/libexposure.so").canonicalFile,
        )
    }

    @Test
    fun privateDirectoriesAreFreshAndNotCreated() {
        val resources = resources()
        val dirs = resources.newPrivateDirectories("run-1")
        assertTrue(dirs.config.parentFile!!.isDirectory)
        assertFalse(dirs.config.exists() || dirs.cache.exists() || dirs.temporary.exists())
        resources.cleanupRuns()
        assertFalse(dirs.config.parentFile!!.exists())
    }
}
