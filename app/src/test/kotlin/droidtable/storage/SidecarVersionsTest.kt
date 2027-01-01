// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SidecarVersionsTest {

    companion object {
        /** A minimal v5 sidecar: rawprepare (item 0) and exposure (item 1) with the given versions. */
        fun xmp(blend: Int = 14, exposureVersion: Int = 7) = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
             <rdf:Description rdf:about="" xmlns:darktable="http://darktable.sf.net/" darktable:xmp_version="5">
              <darktable:history><rdf:Seq>
               <rdf:li darktable:num="0" darktable:operation="rawprepare" darktable:modversion="2" darktable:blendop_version="$blend"/>
               <rdf:li darktable:num="1" darktable:operation="exposure" darktable:modversion="$exposureVersion" darktable:blendop_version="14"/>
              </rdf:Seq></darktable:history>
             </rdf:Description></rdf:RDF></x:xmpmeta>
        """.trimIndent()
    }

    private val blendMessage = "History 0 (rawprepare): unsupported blend version"
    private fun moduleMessage(supported: Int) = "History 1 (exposure): requires current module version $supported; migrations deferred"

    @Test
    fun aNewerBlendVersionIsANewerDarktable() {
        assertEquals(SidecarVersions.NEWER_MESSAGE, SidecarVersions.describe(8, blendMessage, xmp(blend = 15).toByteArray()))
        assertEquals(SidecarVersions.OLDER_MESSAGE, SidecarVersions.describe(8, blendMessage, xmp(blend = 13).toByteArray()))
    }

    @Test
    fun theModuleVersionIsComparedWithTheEnginesOne() {
        assertEquals(SidecarVersions.NEWER_MESSAGE, SidecarVersions.describe(7, moduleMessage(7), xmp(exposureVersion = 8).toByteArray()))
        assertEquals(SidecarVersions.OLDER_MESSAGE, SidecarVersions.describe(7, moduleMessage(7), xmp(exposureVersion = 5).toByteArray()))
    }

    @Test
    fun anUnknownModuleComesFromANewerDarktable() {
        assertEquals(SidecarVersions.NEWER_MESSAGE, SidecarVersions.describe(6, "History 3: missing module spektrafilm", null))
    }

    @Test
    fun anythingElseKeepsTheEnginesMessage() {
        val ok = xmp().toByteArray()
        assertNull(SidecarVersions.describe(9, blendMessage, ok)) // another status
        assertNull(SidecarVersions.describe(8, blendMessage, ok)) // the version matches
        assertNull(SidecarVersions.describe(8, "History 5 (exposure): unsupported blend version", ok)) // no such item
        assertNull(SidecarVersions.describe(8, "unsupported blend version", ok)) // no item named
        assertNull(SidecarVersions.describe(8, blendMessage, "garbage".toByteArray()))
        assertNull(SidecarVersions.describe(8, blendMessage, null))
        assertNull(SidecarVersions.describe(7, "History 1 (exposure): something else", xmp(exposureVersion = 8).toByteArray()))
        assertNull(SidecarVersions.describe(6, "History 3: missing resource", null))
    }

    @Test
    fun theExplanationIsShownWithoutTheOutcomePrefix() {
        assertEquals(SidecarVersions.NEWER_MESSAGE, EngineOutcome.text(EngineOutcome.NATIVE_ERROR, SidecarVersions.NEWER_MESSAGE))
        assertEquals("native-error: decoder failed", EngineOutcome.text(EngineOutcome.NATIVE_ERROR, "decoder failed"))
        assertEquals("timeout: slow", EngineOutcome.text(EngineOutcome.TIMEOUT, "slow"))
    }
}
