// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.AssetSource
import org.json.JSONObject

/** One part of the app with its license: [license] is a short name when stated by its source, else blank. */
data class AboutComponent(val name: String, val license: String, val textPath: String)

/** What the About screen shows; the engine fields are null when the APK carries no readable engine manifest. */
data class AboutInfo(
    val appVersion: String,
    val engineVersion: String?,
    val darktableVersion: String?,
    val components: List<AboutComponent>,
    val sourcesPath: String?,
)

/**
 * Builds the About screen's content from the APK assets: the engine package's manifest, `SOURCES.md` and `licenses/`
 * (tools/New-EnginePackage.ps1; Gradle unpacks them to `droidtable-engine/`) and the app's own license texts in
 * `about/` (copied from the repository's LICENSES by Gradle). Only licenses the repository or the engine package state
 * are named; the other components show their license text as shipped. Pure JVM logic over [AssetSource] (AboutTest).
 */
object AboutLoader {
    const val ENGINE = "droidtable-engine"
    const val OWN = "about"
    /** The project website, linked under the About screen's headline. */
    const val WEBSITE = "https://droidtable.org"

    fun load(assets: AssetSource, appVersion: String): AboutInfo {
        val manifest = try {
            JSONObject(assets.open("$ENGINE/manifest.json").use { it.readBytes().decodeToString() })
        } catch (e: Exception) {
            null
        }
        val licenses = "$ENGINE/licenses"
        val components = mutableListOf<AboutComponent>()
        fun add(name: String, license: String, path: String) {
            if (exists(assets, path)) components += AboutComponent(name, license, path)
        }
        add("Droidtable", "GPL-3.0-or-later", "$licenses/droidtable/COPYING")
        val darktable = manifest?.optString("darktablePackageVersion")?.takeIf { it.isNotBlank() }
        add("darktable" + (darktable?.let { " $it" } ?: ""), "GPL-3.0-or-later", "$licenses/darktable/LICENSE")
        add("Lensfun lens database", "CC BY-SA 3.0", "$licenses/lensfun-database.txt")
        assets.list("$licenses/dependencies").sorted().forEach { port ->
            add(port, "", "$licenses/dependencies/$port/copyright")
        }
        add("Android NDK runtime (LLVM libc++, OpenMP)", "", "$licenses/android-ndk/NOTICE.toolchain")
        add("AndroidX, Jetpack Compose, Kotlin, kotlinx.coroutines", "Apache-2.0", "$OWN/Apache-2.0.txt")
        add("Droidtable icons and branding", "CC0-1.0", "$OWN/CC0-1.0.txt")
        return AboutInfo(
            appVersion = appVersion,
            engineVersion = manifest?.optString("engineVersion")?.takeIf { it.isNotBlank() },
            darktableVersion = darktable,
            components = components,
            sourcesPath = "$ENGINE/SOURCES.md".takeIf { exists(assets, it) },
        )
    }

    /** The text at [path], or null when it cannot be read. */
    fun text(assets: AssetSource, path: String): String? = try {
        assets.open(path).use { it.readBytes().decodeToString() }
    } catch (e: Exception) {
        null
    }

    private fun exists(assets: AssetSource, path: String): Boolean = try {
        assets.open(path).close()
        true
    } catch (e: Exception) {
        false
    }
}
