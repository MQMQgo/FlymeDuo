// SPDX-License-Identifier: GPL-3.0-only
package io.github.yixing233.hyperduo.ui

import android.content.Context
import android.graphics.fonts.SystemFonts
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mqmqgo.flymeduo.backup.SettingsArchive
import io.github.yixing233.hyperduo.Prefs
import io.github.yixing233.hyperduo.TrioSettings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsMigrationTest {
    @Test
    @Suppress("DEPRECATION")
    fun roundTripCoversBothStylesAndAllCurrentPreferenceTypes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val file = File.createTempFile("roundtrip-", ".zip", directory)
        try {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
            val defaults = TrioSettings.defaults().toBundle()
            val settings = defaults.keySet().associateWith { checkNotNull(defaults[it]) }.toMutableMap()
            for (key in Prefs.STYLED_KEYS) {
                settings[Prefs.styledKey(key, Prefs.STYLE_CAPSULE)] = settings.getValue(key)
            }
            settings[Prefs.KEY_RING_LAYOUT] = "3,4|5|7,8|"
            settings[Prefs.KEY_RING_LAYOUT + Prefs.STYLE_SUFFIX] = "1|3|8|6"
            settings[Prefs.KEY_DUAL_STACK_SIM2_ON_TOP] = true
            settings[Prefs.KEY_RING_WARN_NO_SERVICE] = true
            settings[Prefs.KEY_RING_TYPE_SIM] = Prefs.TYPE_SIM_2
            settings[Prefs.KEY_COLOR_LOW_ON_LIGHT] = -123456
            assertTrue(SettingsArchive.export(context, uri, settings))
            SettingsImport.read(context, uri).use {
                assertEquals(settings, it.values)
                assertEquals(0, it.skipped)
            }
            val bytes = file.readBytes()
            file.writeBytes(bytes.copyOf(bytes.size - 20))
            assertTrue(runCatching { SettingsImport.read(context, uri) }.isFailure)
        } finally {
            file.delete()
        }
    }

    @Test
    fun reimportKeepsAnIdenticalFontButRejectsDifferentInvalidBytes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val font = SystemFonts.getAvailableFonts().mapNotNull { it.file }
            .first { it.extension.equals("ttf", ignoreCase = true) && it.canRead() }
        val name = "migration-test-${System.nanoTime()}.ttf"
        val installed = FontInstaller.restore(context, font, name, "")
        val invalid = File.createTempFile("invalid-font-", ".ttf", context.cacheDir)
        try {
            assertEquals(installed, FontInstaller.restore(context, font, name, installed.absolutePath))
            // Match the length too, so a size-only comparison cannot pass.
            java.io.RandomAccessFile(invalid, "rw").use { it.setLength(font.length()) }
            assertTrue(runCatching {
                FontInstaller.restore(context, invalid, name, installed.absolutePath)
            }.isFailure)
            assertArrayEquals(font.readBytes(), installed.readBytes())
        } finally {
            invalid.delete()
            installed.delete()
        }
    }

    @Test
    fun oldThreeZoneRingAndFourZoneCapsuleUseTheCorrectSlots() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-layout-test"
        val xml = """
            <map>
                <string name="ring_layout">3|5|2,8</string>
                <string name="ring_layout@capsule">1|3|8|6</string>
            </map>
        """.trimIndent()
        val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            SettingsImport.parse(xml.toByteArray()).use { backup ->
                val editor = preferences.edit().clear()
                for ((key, value) in backup.values) editor.putString(key, value as String)
                assertTrue(editor.commit())
            }
            val ring = TrioSettings.from(preferences, 3f, Prefs.STYLE_RING)
            val capsule = TrioSettings.from(preferences, 3f, Prefs.STYLE_CAPSULE)
            assertArrayEquals(intArrayOf(Prefs.PART_SIM_1, Prefs.PART_SIM_2), ring.ringZones[2])
            assertTrue(ring.showSim1)
            assertTrue(ring.ringZones[3].isEmpty())
            assertEquals("1|3|8|6", Prefs.encodeLayout(capsule.ringZones))
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test
    fun mirrorReplacesBothLayoutsAndRemovesStaleCapsuleOverrides() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = context.getSharedPreferences("migration-source", Context.MODE_PRIVATE)
        val remote = context.getSharedPreferences("migration-remote", Context.MODE_PRIVATE)
        val wifi = Prefs.KEY_SHOW_WIFI + Prefs.STYLE_SUFFIX
        try {
            assertTrue(source.edit().clear()
                .putInt(Prefs.KEY_TRIO_STYLE, Prefs.STYLE_CAPSULE)
                .putBoolean(Prefs.KEY_SHOW_WIFI, true)
                .putString(Prefs.KEY_RING_LAYOUT, "3|5|7,8|")
                .putString(Prefs.KEY_RING_LAYOUT + Prefs.STYLE_SUFFIX, "1|3|8|6")
                .commit())
            assertTrue(remote.edit().clear().putBoolean(wifi, false).commit())
            val editor = remote.edit()
            SettingsRepository(context).mirrorSettings(source, editor)
            assertTrue(editor.commit())
            assertFalse(remote.contains(wifi))
            val capsule = TrioSettings.from(remote, 3f)
            assertEquals(Prefs.STYLE_CAPSULE, capsule.trioStyle)
            assertTrue(capsule.showWifi)
            assertEquals("1|3|8|6", Prefs.encodeLayout(capsule.ringZones))
            val ring = TrioSettings.from(remote, 3f, Prefs.STYLE_RING)
            assertEquals("3|5|7,8|", Prefs.encodeLayout(ring.ringZones))
            assertTrue(remote.edit().putBoolean(Prefs.KEY_SHOW_WIFI, false).commit())
            assertFalse(TrioSettings.from(remote, 3f).showWifi)
        } finally {
            context.deleteSharedPreferences("migration-source")
            context.deleteSharedPreferences("migration-remote")
        }
    }

    @Test
    fun updateAlwaysSelectsTheNewPackageWhenTheExporterIsListedFirst() {
        val base = "https://raw.githubusercontent.com/MQMQgo/FlymeDuo/" + "a".repeat(40)
        val mainName = "FlymeDuo-1.7.5-flyme.79.apk"
        val exporter = JSONObject().put("name", "FlymeDuo-Exporter.apk").put("id", 1)
        val assets = JSONArray().put(exporter)
        val release = JSONObject().put("tag_name", "v1.7.5-flyme.79").put("assets", assets)
        assertTrue(runCatching { parseRelease(release) }.isFailure)
        release.put("body", "[Download]($base/$mainName)")
        assertEquals("$base/$mainName", parseRelease(release).apkUrl)
        assets.put(JSONObject().put("name", mainName).put("id", 2))
        assertEquals(2L, parseRelease(release).assetId)
    }

    @Test
    fun rawXmlRetainsOldKeysAndNeverResolvesAnExternalFontPath() {
        val xml = """
            <map>
                <boolean name="show_mobile_type" value="true" />
                <int name="ring_slots_v2" value="321" />
                <int name="glyph_scale_half_pct" value="177" />
                <string name="font_path">/old/fonts/demo.ttf</string>
                <boolean name="unsupported" value="true" />
            </map>
        """.trimIndent()
        SettingsImport.parse(xml.toByteArray()).use {
            assertEquals(321, it.values[Prefs.KEY_RING_SLOTS_V2])
            assertEquals(true, it.values[Prefs.KEY_SHOW_MOBILE_TYPE])
            assertEquals(89, it.values[Prefs.KEY_GLYPH_SCALE])
            assertTrue(it.missingFont)
            assertEquals(1, it.skipped)
        }
    }

    @Test
    fun invalidInputCannotBecomeAReplacementConfiguration() {
        val xml = listOf(
            "<map/>",
            """<map><int name="unknown" value="3"/></map>""",
            """<map flymeduo="2"><boolean name="enabled" value="true"/></map>""",
            """<map><string name="show_sim_2@capsule">false</string></map>""",
            """<map><int name="trio_style" value="1"/><int name="trio_style" value="2"/></map>""",
            """<map><boolean name="enabled" value="true"/>""",
            """<!DOCTYPE map><map><boolean name="enabled" value="true"/></map>""",
        )
        for (document in xml) {
            assertTrue(document, runCatching { SettingsImport.parse(document.toByteArray()) }.isFailure)
        }
    }
}
