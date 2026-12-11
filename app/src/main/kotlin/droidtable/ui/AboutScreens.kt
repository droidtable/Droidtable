// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import droidtable.R
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import droidtable.engine.AndroidAssetSource
import droidtable.engine.AssetSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * The About screen: app and engine versions, the GPL notice, the corresponding-source pointers (the engine package's
 * SOURCES.md) and every component with its license text. The content comes from AboutLoader (JVM-tested in AboutTest);
 * this Compose layer only lays it out and opens a text, which cannot run as a JVM test and is checked on the phone.
 */

@Composable
fun AboutScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val assets = remember { AndroidAssetSource(context.assets) }
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
    }
    val info by produceState<AboutInfo?>(null) { value = withContext(Dispatchers.IO) { AboutLoader.load(assets, version) } }
    // the launcher icon is adaptive (mipmap-anydpi), which painterResource cannot load: draw the drawable once
    val appIcon = remember {
        runCatching {
            val d = context.getDrawable(R.mipmap.ic_launcher_round)!!
            val size = (48 * context.resources.displayMetrics.density).toInt()
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, size, size)
            d.draw(Canvas(bitmap))
            bitmap.asImageBitmap()
        }.getOrNull()
    }
    var shown by remember { mutableStateOf<Pair<String, String>?>(null) }
    BackHandler { if (shown != null) shown = null else onClose() }
    val open = shown
    if (open != null) {
        LicenseText(open.first, open.second, assets) { shown = null }
        return
    }
    Column(Modifier.fillMaxSize()) {
        TitleBar("About Droidtable", onClose)
        val about = info ?: return@Column
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    appIcon?.let { Image(it, "Droidtable icon", Modifier.padding(end = 12.dp).size(48.dp)) }
                    Text("Droidtable ${about.appVersion}", style = MaterialTheme.typography.headlineSmall)
                }
                Text(
                    buildAnnotatedString {
                        withLink(
                            LinkAnnotation.Url(
                                AboutLoader.WEBSITE,
                                TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline)),
                            ),
                        ) { append(AboutLoader.WEBSITE.removePrefix("https://")) }
                    },
                    Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodyLarge,
                )
                val engine = listOfNotNull(
                    about.engineVersion?.let { "Engine $it" },
                    about.darktableVersion?.let { "darktable $it" },
                ).joinToString(", ")
                if (engine.isNotEmpty()) Text(engine, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "A RAW photo editor for Android built on darktable's image processing engine " +
                        "(https://www.darktable.org). It reads and writes darktable's XMP sidecars.",
                    Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Droidtable is free software: you can redistribute it and/or modify it under the terms of the GNU " +
                        "General Public License as published by the Free Software Foundation, either version 3 of the " +
                        "License, or (at your option) any later version. It is distributed in the hope that it will be " +
                        "useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or " +
                        "FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.",
                    Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall,
                )
            }
            about.sourcesPath?.let { path ->
                item {
                    SectionTitle("Source code")
                    ComponentRow("Corresponding source", "Where the source of every part is") { shown = "Source code" to path }
                }
            }
            item { SectionTitle("Licenses") }
            items(about.components) { c ->
                ComponentRow(c.name, c.license.ifBlank { "License text" }) { shown = c.name to c.textPath }
            }
        }
    }
}

@Composable
private fun TitleBar(title: String, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClose) { Text("\u2715", fontSize = 22.sp) }
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(top = 20.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun ComponentRow(name: String, detail: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp)) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider()
}

/** One license text, line by line in a lazy list: the NDK toolchain notice alone is about 800 KB. */
@Composable
private fun LicenseText(title: String, path: String, assets: AssetSource, onBack: () -> Unit) {
    val lines by produceState<List<String>?>(null, path) {
        value = withContext(Dispatchers.IO) { (AboutLoader.text(assets, path) ?: "The text could not be read.").lines() }
    }
    Column(Modifier.fillMaxSize()) {
        TitleBar(title, onBack)
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            items(lines ?: emptyList()) { line ->
                Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
            }
        }
    }
}
