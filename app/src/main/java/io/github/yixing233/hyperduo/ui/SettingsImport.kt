// SPDX-License-Identifier: GPL-3.0-only
package io.github.yixing233.hyperduo.ui

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.util.Xml
import io.github.mqmqgo.flymeduo.backup.SettingsArchive
import io.github.mqmqgo.flymeduo.backup.copyLimitedTo
import io.github.yixing233.hyperduo.Prefs
import io.github.yixing233.hyperduo.TrioSettings
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.roundToInt

/** A validated snapshot. Only the confirmation button can publish it to the module. */
internal class SettingsImport private constructor(
    val values: Map<String, Any>,
    val skipped: Int,
    val font: File?,
) : Closeable {
    val fontName = (values[Prefs.KEY_FONT_PATH] as? String).orEmpty().substringAfterLast('/')
    val missingFont = font == null && fontName.isNotBlank()

    override fun close() {
        font?.delete()
    }

    companion object {
        /** Keep the exact bytes we preview even when the document provider changes later. */
        fun read(context: Context, uri: Uri): SettingsImport {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT)
            val cache = context.cacheDir
            val source = File.createTempFile("settings-", ".tmp", cache)
            try {
                checkNotNull(context.contentResolver.openInputStream(uri)).buffered().use { input ->
                    input.mark(2)
                    val isZip = input.read() == 'P'.code && input.read() == 'K'.code
                    input.reset()
                    if (!isZip) {
                        val xml = ByteArrayOutputStream()
                        input.copyLimitedTo(xml, SettingsArchive.MAX_XML)
                        return parse(xml.toByteArray())
                    }
                    source.outputStream().use { input.copyLimitedTo(it, SettingsArchive.MAX_FONT + 1024 * 1024) }
                }
                return readZip(source, cache)
            } finally {
                source.delete()
            }
        }

        private fun readZip(source: File, cache: File): SettingsImport = ZipFile(source).use { zip ->
            val xml = requireNotNull(zip.getEntry(SettingsArchive.SETTINGS))
            val font = zip.getEntry(SettingsArchive.FONT)
            require(zip.size() == if (font == null) 1 else 2)
            val buffer = ByteArrayOutputStream()
            zip.copyEntry(xml, buffer, SettingsArchive.MAX_XML)
            val parsed = parse(buffer.toByteArray())
            if (font == null) return parsed
            require(parsed.fontName.isNotBlank())
            // Never resolve a ZIP member name or an imported font_path against the filesystem.
            val staged = File.createTempFile("font-", ".tmp", cache)
            try {
                staged.outputStream().use { zip.copyEntry(font, it, SettingsArchive.MAX_FONT) }
                SettingsImport(parsed.values, parsed.skipped, staged)
            } catch (error: Exception) {
                staged.delete()
                throw error
            }
        }

        private fun ZipFile.copyEntry(entry: ZipEntry, output: OutputStream, limit: Int) {
            require(entry.size in 1L..limit.toLong())
            CheckedInputStream(getInputStream(entry), CRC32()).use {
                it.copyLimitedTo(output, limit)
                require(it.checksum.value == entry.crc)
            }
        }

        /** Android's ordinary SharedPreferences XML is also accepted as a standalone file. */
        internal fun parse(bytes: ByteArray): SettingsImport {
            val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
            require(!text.contains("<!DOCTYPE"))
            val xml = Xml.newPullParser()
            xml.setInput(text.reader())
            require(xml.nextTag() == XmlPullParser.START_TAG && xml.name == "map")
            val version = xml.getAttributeValue(null, "flymeduo")
            require(version == null || version == "1")
            val entries = mutableMapOf<String, Any>()
            while (xml.nextTag() == XmlPullParser.START_TAG) {
                val key = requireNotNull(xml.getAttributeValue(null, "name"))
                require(key.isNotBlank() && key !in entries)
                val value = xml.getAttributeValue(null, "value")
                entries[key] = when (xml.name) {
                    "string" -> xml.nextText()
                    "int", "boolean" -> {
                        val parsed = if (xml.name == "int") requireNotNull(value).toInt()
                            else requireNotNull(value).toBooleanStrict()
                        require(xml.nextTag() == XmlPullParser.END_TAG)
                        parsed
                    }
                    else -> error("Unsupported preference type")
                }
            }
            require(xml.name == "map")
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                require(xml.eventType == XmlPullParser.TEXT && xml.isWhitespace)
            }
            return validate(entries)
        }

        // Reuse the exact key and type contract sent to SystemUI, plus earlier storage formats.
        @Suppress("DEPRECATION")
        private val schema by lazy {
            TrioSettings.defaults().apply { trioStyle = Prefs.STYLE_RING }.toBundle().apply {
                putInt(Prefs.KEY_RING_SLOTS, 0)
                putInt(Prefs.KEY_RING_SLOTS_V2, 0)
                putInt(Prefs.KEY_OUT_TYPE_SIZE, 0)
                putBoolean(Prefs.KEY_SHOW_MOBILE_TYPE, false)
            }
        }

        @Suppress("DEPRECATION")
        private fun validate(entries: MutableMap<String, Any>): SettingsImport {
            // HyperDuo 1.8 stores these in half-percent and half-dp units.
            for ((source, target) in mapOf(
                "glyph_scale_half_pct" to Prefs.KEY_GLYPH_SCALE,
                "glyph_dx_half_dp" to Prefs.KEY_GLYPH_OFFSET_X,
                "glyph_dy_half_dp" to Prefs.KEY_GLYPH_OFFSET_Y,
            )) {
                val half = entries.remove(source) ?: continue
                require(half is Int)
                entries[target] = (half / 2.0).roundToInt()
            }
            val values = mutableMapOf<String, Any>()
            for ((key, value) in entries) {
                val base = Prefs.styledBase(key)
                if (key != base && base !in Prefs.STYLED_KEYS) continue
                val expected = schema[base] ?: continue
                require(expected.javaClass == value.javaClass)
                if (value is String) {
                    require(value.length <= 1024)
                    if (base == Prefs.KEY_RING_LAYOUT || base == Prefs.KEY_OUT_ORDER) {
                        require(value.all { it in "0123456789,| " })
                    }
                }
                values[key] = value
            }
            require(values.isNotEmpty())
            return SettingsImport(values, entries.size - values.size, null)
        }
    }
}
