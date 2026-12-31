// SPDX-License-Identifier: GPL-3.0-only
package io.github.mqmqgo.flymeduo.backup

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.util.Xml
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Shared by the module and the old-package exporter. No framework connection is needed. */
internal object SettingsArchive {
    const val MODULE = "io.github.mqmqgo.flymeduo"
    const val LEGACY_PACKAGE = "io.github.yixing233.hyperduo"
    const val EXPORT_ACTIVITY = "io.github.mqmqgo.flymeduo.migration.ExportActivity"
    const val PREFERENCES = "hyperduo_settings"
    const val FILE_NAME = "FlymeDuo-Settings.zip"
    const val SETTINGS = "hyperduo_settings.xml"
    const val FONT = "font"
    const val MAX_XML = 128 * 1024
    const val MAX_FONT = 64 * 1024 * 1024
    private const val FONT_KEY = "font_path"

    /** Returns false if a previously selected font is missing or too large to include. */
    fun export(context: Context, uri: Uri, values: Map<String, *>): Boolean {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
        val path = (values[FONT_KEY] as? String).orEmpty()
        val font = if (path.isBlank()) null else localFont(context, path)
        val xml = encode(values)
        require(xml.size <= MAX_XML)
        val output = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(SETTINGS))
            zip.write(xml)
            zip.closeEntry()
            if (font != null) {
                zip.putNextEntry(ZipEntry(FONT))
                font.inputStream().use { it.copyLimitedTo(zip, MAX_FONT) }
                zip.closeEntry()
            }
        }
        return path.isBlank() || font != null
    }

    // Never copy a path outside the current app's own font directories.
    private fun localFont(context: Context, path: String): File? {
        val file = File(path).canonicalFile
        val ours = context.externalMediaDirs.filterNotNull().any {
            file.parentFile == File(it, "fonts").canonicalFile
        }
        return file.takeIf { ours && it.isFile && it.canRead() && it.length() in 1L..MAX_FONT.toLong() }
    }

    /** Preserve absent keys and both sets of per-style overrides, including legacy keys. */
    private fun encode(values: Map<String, *>): ByteArray {
        val bytes = ByteArrayOutputStream()
        val xml = Xml.newSerializer()
        xml.setOutput(bytes, "UTF-8")
        xml.startDocument("UTF-8", true)
        xml.startTag(null, "map").attribute(null, "flymeduo", "1")
        for ((key, value) in values.toSortedMap()) {
            val tag = when (value) {
                is Boolean -> "boolean"
                is Int -> "int"
                is String -> "string"
                else -> continue
            }
            xml.startTag(null, tag).attribute(null, "name", key)
            if (value is String) {
                // Old absolute paths stop working as soon as the old package is removed.
                xml.text(if (key == FONT_KEY) File(value).name else value)
            } else {
                xml.attribute(null, "value", value.toString())
            }
            xml.endTag(null, tag)
        }
        xml.endTag(null, "map")
        xml.endDocument()
        return bytes.toByteArray()
    }
}

/** Also bound decompressed bytes when an archive lies about its entry sizes. */
internal fun InputStream.copyLimitedTo(target: OutputStream, limit: Int) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0
    while (true) {
        val read = read(buffer)
        if (read == -1) return
        total += read
        require(total <= limit)
        target.write(buffer, 0, read)
    }
}
