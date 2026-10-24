// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Read access to the engine files packaged as APK assets. */
interface AssetSource {
    fun open(path: String): InputStream
    /** Names of the children of [path]; empty for files and unknown paths. */
    fun list(path: String): List<String>
}

/** One actionable startup problem. [code] is stable; [message] says what to do. */
data class EngineDiagnostic(val code: String, val message: String)

class EngineStartupException(val diagnostics: List<EngineDiagnostic>) :
    Exception(diagnostics.joinToString("; ") { "${it.code}: ${it.message}" })

/** Directories handed to the native engine at initialization. */
data class EngineDirectories(
    val resourceDirectory: File,
    val moduleDirectory: File,
)

/** Per-process directories darktable creates and owns; they must not exist before initialization. */
data class PrivateDirectories(
    val config: File,
    val cache: File,
    val temporary: File,
)

/** What the worker needs from the prepared engine files; [EngineResources] implements it. */
interface EngineFiles {
    fun prepare(): EngineDirectories
    fun newPrivateDirectories(runId: String): PrivateDirectories
    fun cleanupRuns()
}

/**
 * Prepares what darktable needs on disk, without touching native code.
 *
 * darktable expects `share/darktable`, `share/lensfun` and a module directory with
 * `plugins/lib<name>.so` and `plugins/imageio/format/lib<name>.so`. Android installs only flat
 * libraries into [nativeLibraryDir], and executable code may be loaded only from there (not from
 * app data). So the module directory is a tree of symbolic links to the installed libraries, and
 * the data files are extracted once per engine package into [root].
 */
class EngineResources(
    private val assets: AssetSource,
    private val nativeLibraryDir: File,
    private val root: File,
    private val supportedAbis: List<String>,
    private val assetRoot: String = "darkdroid-engine",
) : EngineFiles {
    private val runsDirectory get() = File(root, "runs")

    fun readLayout(): EngineLayout {
        val layout = try {
            assets.open("$assetRoot/layout.json").use { EngineLayout.parse(it.readBytes().decodeToString()) }
        } catch (e: Exception) {
            throw EngineStartupException(
                listOf(
                    EngineDiagnostic(
                        "layout-missing",
                        "The APK has no readable $assetRoot/layout.json (${e.message}). " +
                            "Build the app with darkdroid.enginePackage set so that prepareEngine runs.",
                    ),
                ),
            )
        }
        if (layout.layoutVersion != EngineLayout.SUPPORTED_LAYOUT_VERSION) {
            throw EngineStartupException(
                listOf(
                    EngineDiagnostic(
                        "layout-version",
                        "layout.json is version ${layout.layoutVersion}, this app understands " +
                            "${EngineLayout.SUPPORTED_LAYOUT_VERSION}. Rebuild app and engine package together.",
                    ),
                ),
            )
        }
        return layout
    }

    /**
     * Makes the engine directories ready and validated. Safe to call in every engine process start:
     * an up-to-date extraction is reused, a half-finished one is discarded.
     */
    override fun prepare(): EngineDirectories {
        val layout = readLayout()
        val problems = mutableListOf<EngineDiagnostic>()
        if (layout.abi !in supportedAbis) {
            problems += EngineDiagnostic(
                "abi",
                "The engine is built for ${layout.abi}, this device supports ${supportedAbis.joinToString()}.",
            )
        }
        problems += missingLibraries(layout)
        if (problems.isNotEmpty()) throw EngineStartupException(problems)

        root.mkdirs()
        val target = File(root, layout.versionDirectoryName)
        if (!File(target, READY_MARKER).isFile) {
            val staging = File(root, "staging-${System.nanoTime()}")
            try {
                extractShare(staging)
                File(staging, READY_MARKER).writeText(layout.packageSha256)
                target.deleteRecursively()
                Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                ensureModuleLinks(layout, target)
            } catch (e: IOException) {
                staging.deleteRecursively()
                throw EngineStartupException(
                    listOf(
                        EngineDiagnostic(
                            "extract-failed",
                            "Cannot prepare the engine files in $root: ${e.message}. Check free storage.",
                        ),
                    ),
                )
            }
        }
        removeOtherVersions(target)
        try {
            ensureModuleLinks(layout, target)
        } catch (e: IOException) {
            throw EngineStartupException(
                listOf(EngineDiagnostic("extract-failed", "Cannot link the engine modules in $target: ${e.message}.")),
            )
        }
        val directories = EngineDirectories(File(target, "share/darktable"), File(target, "modules"))
        val invalid = validate(layout, directories)
        if (invalid.isNotEmpty()) {
            // A damaged extraction must not be trusted again.
            target.deleteRecursively()
            throw EngineStartupException(invalid)
        }
        return directories
    }

    /** Fresh, not yet existing config/cache/tmp directories for one engine initialization. */
    override fun newPrivateDirectories(runId: String): PrivateDirectories {
        require(runId.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Invalid run id" }
        val run = File(runsDirectory, runId)
        if (!run.isDirectory && !run.mkdirs()) {
            throw EngineStartupException(
                listOf(EngineDiagnostic("run-directory", "Cannot create $run; check free storage.")),
            )
        }
        return PrivateDirectories(File(run, "config"), File(run, "cache"), File(run, "tmp"))
    }

    /** Removes the private directories of finished or crashed runs. Call before the engine starts. */
    override fun cleanupRuns() {
        runsDirectory.deleteRecursively()
    }

    private fun missingLibraries(layout: EngineLayout): List<EngineDiagnostic> {
        val missing = (layout.iopModules + layout.formatModules).map { it.library }.distinct()
            .filterNot { File(nativeLibraryDir, it).isFile }
        if (missing.isEmpty()) return emptyList()
        return listOf(
            EngineDiagnostic(
                "library-missing",
                "${missing.size} engine libraries are missing from $nativeLibraryDir " +
                    "(first: ${missing.first()}). The app must be installed with " +
                    "extractNativeLibs=true and the engine package packaged into jniLibs.",
            ),
        )
    }

    private fun extractShare(staging: File) {
        copyAssetTree("$assetRoot/share", File(staging, "share"))
    }

    private fun copyAssetTree(assetPath: String, destination: File) {
        val children = assets.list(assetPath)
        if (children.isEmpty()) {
            destination.parentFile?.mkdirs()
            assets.open(assetPath).use { input -> destination.outputStream().use { input.copyTo(it) } }
        } else {
            destination.mkdirs()
            children.forEach { copyAssetTree("$assetPath/$it", File(destination, it)) }
        }
    }

    /**
     * Android gives an app a new native library directory on every install or update, while the
     * extracted data stays valid; so the links are rebuilt whenever the directory they point to changed.
     */
    private fun ensureModuleLinks(layout: EngineLayout, target: File) {
        val marker = File(target, LINKS_MARKER)
        val libraryPath = nativeLibraryDir.path
        if (marker.isFile && marker.readText() == libraryPath) return
        val modules = File(target, "modules")
        modules.deleteRecursively()
        buildModuleTree(layout, modules)
        marker.writeText(libraryPath)
    }

    private fun buildModuleTree(layout: EngineLayout, modules: File) {
        val plugins = File(modules, "plugins").also { it.mkdirs() }
        val formats = File(plugins, "imageio/format").also { it.mkdirs() }
        link(layout.iopModules, plugins)
        link(layout.formatModules, formats)
    }

    private fun link(modules: List<ModuleLink>, directory: File) {
        modules.forEach {
            Files.createSymbolicLink(File(directory, it.link).toPath(), File(nativeLibraryDir, it.library).toPath())
        }
    }

    private fun removeOtherVersions(current: File) {
        root.listFiles()?.filter { it != current && (it.name.startsWith("engine-") || it.name.startsWith("staging-")) }
            ?.forEach { it.deleteRecursively() }
    }

    private fun validate(layout: EngineLayout, directories: EngineDirectories): List<EngineDiagnostic> {
        val problems = mutableListOf<EngineDiagnostic>()
        val share = directories.resourceDirectory.parentFile
        layout.requiredResources.filterNot { File(share, it).isFile }.forEach {
            problems += EngineDiagnostic("resource-missing", "Required darktable resource is missing: ${File(share, it)}.")
        }
        if (!File(share, "lensfun").isDirectory) {
            problems += EngineDiagnostic("resource-missing", "Lens database directory is missing: ${File(share, "lensfun")}.")
        }
        val broken = (layout.iopModules.map { File(directories.moduleDirectory, "plugins/${it.link}") } +
            layout.formatModules.map { File(directories.moduleDirectory, "plugins/imageio/format/${it.link}") })
            .filterNot { it.isFile && it.canRead() }
        if (broken.isNotEmpty()) {
            problems += EngineDiagnostic(
                "module-link-broken",
                "${broken.size} module links do not resolve to an installed library (first: ${broken.first()}).",
            )
        }
        return problems
    }

    companion object {
        private const val READY_MARKER = ".ready"
        private const val LINKS_MARKER = ".module-links"
    }
}
