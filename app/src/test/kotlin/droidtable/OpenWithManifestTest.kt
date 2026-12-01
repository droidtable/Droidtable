// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import droidtable.storage.PhotoFolder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The "Open with" registration (Step 5): MainActivity's ACTION_VIEW filter must match every editable extension
 * (RAW and non-RAW) in both letter cases, with an image mime type or application/octet-stream, and must not
 * match non-images or non-image mime types. Queried through the real PackageManager against the merged
 * manifest, so the pathPattern glob semantics are the device's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenWithManifestTest {

    private fun matches(pm: PackageManager, packageName: String, fileName: String, type: String): Boolean {
        val uri = Uri.parse(
            "content://com.android.externalstorage.documents/document/primary%3ADocuments%2FDroidtable%2F$fileName",
        )
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
        return pm.queryIntentActivities(intent, 0).any { it.activityInfo.packageName == packageName }
    }

    @Test
    fun viewFilterMatchesEveryEditableExtensionInBothCases() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        for (ext in PhotoFolder.RAW_EXTENSIONS + PhotoFolder.NON_RAW_EXTENSIONS) {
            assertTrue("upper .$ext as octet-stream", matches(pm, app.packageName, "IMG_0001.${ext.uppercase()}", "application/octet-stream"))
            assertTrue("lower .$ext as image/*", matches(pm, app.packageName, "img_0001.$ext", "image/$ext"))
        }
        // the common cases explicitly
        assertTrue(matches(pm, app.packageName, "photo.jpg", "image/jpeg"))
        assertTrue(matches(pm, app.packageName, "photo.PNG", "image/png"))
        assertTrue(matches(pm, app.packageName, "Z52_6429.NEF", "application/octet-stream"))
    }

    @Test
    fun viewFilterRejectsNonImagesAndNonImageMimeTypes() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        assertFalse(matches(pm, app.packageName, "notes.txt", "application/octet-stream"))
        assertFalse(matches(pm, app.packageName, "notes.txt", "text/plain"))
        // an image extension with a non-image mime type does not match either (mimeType is required)
        assertFalse(matches(pm, app.packageName, "photo.jpg", "text/plain"))
    }
}
