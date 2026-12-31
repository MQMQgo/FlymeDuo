// SPDX-License-Identifier: GPL-3.0-only
package io.github.mqmqgo.flymeduo.migration

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import io.github.mqmqgo.flymeduo.backup.SettingsArchive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ExportActivity : ComponentActivity() {
    private val preferences by lazy { getSharedPreferences(SettingsArchive.PREFERENCES, MODE_PRIVATE) }
    private val returnToModule by lazy {
        callingPackage == SettingsArchive.MODULE &&
            packageManager.checkSignatures(packageName, SettingsArchive.MODULE) ==
                PackageManager.SIGNATURE_MATCH
    }
    private lateinit var export: Button
    private lateinit var status: TextView

    private val createBackup = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            export.isEnabled = false
            status.setText(R.string.exporter_working)
            try {
                val complete = withContext(Dispatchers.IO) {
                    SettingsArchive.export(applicationContext, uri, preferences.all)
                }
                if (returnToModule) {
                    // Hand back only the document the user just chose to create.
                    setResult(RESULT_OK, Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    finish()
                } else {
                    status.setText(if (complete) R.string.exporter_done else R.string.exporter_missing_font)
                }
            } catch (_: Exception) {
                status.setText(R.string.exporter_failed)
            } finally {
                export.isEnabled = !isFinishing
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.export_settings)
        export = findViewById(R.id.export)
        status = findViewById(R.id.status)
        val count = preferences.all.size
        if (count == 0) {
            status.setText(R.string.exporter_empty)
            export.isEnabled = false
            return
        }
        status.text = resources.getQuantityString(R.plurals.exporter_found, count, count)
        if (returnToModule) export.setText(R.string.exporter_continue)
        export.setOnClickListener {
            try {
                createBackup.launch(SettingsArchive.FILE_NAME)
            } catch (_: android.content.ActivityNotFoundException) {
                status.setText(R.string.exporter_no_picker)
            }
        }
    }
}
