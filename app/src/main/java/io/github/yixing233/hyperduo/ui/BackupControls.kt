// SPDX-License-Identifier: GPL-3.0-only
package io.github.yixing233.hyperduo.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.mqmqgo.flymeduo.backup.SettingsArchive
import io.github.yixing233.hyperduo.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference

/** Keep the validated document across rotations and out of the lazy list's item lifetime. */
internal class BackupController(private val repository: SettingsRepository) : ViewModel() {
    var pending by mutableStateOf<SettingsImport?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableIntStateOf(0)

    fun export(uri: Uri) = runOperation(R.string.backup_export_failed) {
        val complete = withContext(Dispatchers.IO) { repository.exportSettings(uri) }
        if (complete) R.string.backup_exported else R.string.backup_exported_without_font
    }

    fun open(uri: Uri) = runOperation(R.string.backup_invalid) {
        pending = withContext(Dispatchers.IO) { repository.readBackup(uri) }
        0
    }

    fun cancel() {
        if (busy) return
        pending?.close()
        pending = null
    }

    fun confirm() {
        val backup = pending ?: return
        runOperation(R.string.backup_import_failed) {
            try {
                withContext(Dispatchers.IO) { repository.restoreSettings(backup) }
                R.string.backup_imported
            } finally {
                backup.close()
                pending = null
            }
        }
    }

    private fun runOperation(failure: Int, task: suspend () -> Int) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                message = task()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = failure
            } finally {
                busy = false
            }
        }
    }

    override fun onCleared() {
        pending?.close()
    }
}

internal class BackupActions(
    val busy: Boolean,
    val migrate: (() -> Unit)?,
    val open: () -> Unit,
    val save: () -> Unit,
)

@Composable
internal fun rememberBackupActions(
    repository: SettingsRepository,
    showMessage: (String) -> Unit,
    onRestored: () -> Unit,
): BackupActions {
    val context = LocalContext.current
    val controller = viewModel { BackupController(repository) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        it?.let(controller::export)
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let(controller::open)
    }
    val migrate = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) it.data?.data?.let(controller::open)
    }
    val exporter = remember { ComponentName(SettingsArchive.LEGACY_PACKAGE, SettingsArchive.EXPORT_ACTIVITY) }
    var canMigrate by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val pm = context.packageManager
        canMigrate = runCatching {
            pm.getActivityInfo(exporter, 0).exported &&
                pm.checkSignatures(context.packageName, exporter.packageName) == PackageManager.SIGNATURE_MATCH
        }.getOrDefault(false)
    }
    LaunchedEffect(controller.message) {
        val message = controller.message
        if (message != 0) {
            if (message == R.string.backup_imported) onRestored()
            showMessage(context.getString(message))
            controller.message = 0
        }
    }
    controller.pending?.let { ImportDialog(it, controller) }

    fun launchPicker(action: () -> Unit) {
        try {
            action()
        } catch (_: ActivityNotFoundException) {
            showMessage(context.getString(R.string.backup_no_picker))
        }
    }
    return BackupActions(
        busy = controller.busy,
        migrate = if (canMigrate) {
            { launchPicker { migrate.launch(Intent().setComponent(exporter)) } }
        } else null,
        open = { launchPicker { open.launch(arrayOf("*/*")) } },
        save = { launchPicker { save.launch(SettingsArchive.FILE_NAME) } },
    )
}

@Composable
internal fun BackupCard(actions: BackupActions) {
    Card {
        actions.migrate?.let { migrate ->
            ArrowPreference(
                title = stringResource(R.string.backup_migrate),
                summary = stringResource(R.string.backup_migrate_summary),
                insideMargin = SettingsItemMargin,
                enabled = !actions.busy,
                onClick = migrate,
            )
        }
        ArrowPreference(
            title = stringResource(R.string.backup_import),
            summary = stringResource(R.string.backup_import_summary),
            insideMargin = SettingsItemMargin,
            enabled = !actions.busy,
            onClick = actions.open,
        )
        ArrowPreference(
            title = stringResource(R.string.backup_export),
            summary = stringResource(R.string.backup_export_summary),
            insideMargin = SettingsItemMargin,
            enabled = !actions.busy,
            onClick = actions.save,
        )
    }
}

@Composable
private fun ImportDialog(backup: SettingsImport, controller: BackupController) {
    val count = backup.values.size
    val summary = mutableListOf(pluralStringResource(R.plurals.backup_confirm_summary, count, count))
    if (backup.skipped > 0) {
        summary += pluralStringResource(R.plurals.backup_skipped, backup.skipped, backup.skipped)
    }
    if (backup.missingFont) summary += stringResource(R.string.backup_missing_font)
    if (backup.font != null) summary += stringResource(R.string.backup_font, backup.fontName)
    OverlayDialog(
        show = true,
        title = stringResource(R.string.backup_confirm_title),
        summary = summary.joinToString("\n"),
        onDismissRequest = controller::cancel,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(
                text = stringResource(R.string.cancel),
                onClick = controller::cancel,
                enabled = !controller.busy,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = controller::confirm,
                enabled = !controller.busy,
                colors = ButtonDefaults.buttonColorsPrimary(),
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(if (controller.busy) R.string.backup_importing else R.string.backup_confirm))
            }
        }
    }
}
