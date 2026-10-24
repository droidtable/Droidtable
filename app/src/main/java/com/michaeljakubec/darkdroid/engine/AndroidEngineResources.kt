// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

import android.content.Context
import android.content.res.AssetManager
import android.os.Build
import java.io.File
import java.io.InputStream

class AndroidAssetSource(private val assets: AssetManager) : AssetSource {
    override fun open(path: String): InputStream = assets.open(path)
    override fun list(path: String): List<String> = assets.list(path)?.toList() ?: emptyList()
}

/**
 * Engine files live in no-backup app storage: they are reproducible from the APK, so Android must
 * not back them up. Only the `:engine` process should call this.
 */
fun EngineResources.Companion.forContext(context: Context): EngineResources = EngineResources(
    assets = AndroidAssetSource(context.assets),
    nativeLibraryDir = File(context.applicationInfo.nativeLibraryDir),
    root = File(context.noBackupFilesDir, "darkdroid"),
    supportedAbis = Build.SUPPORTED_ABIS.toList(),
)
