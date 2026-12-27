package com.mzgszm.apkofframp.ui

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mzgszm.apkofframp.graph
import com.mzgszm.apkofframp.system.ScreenLock
import kotlinx.coroutines.launch

/** Returns what "Export settings" does. The question, the screen lock, the file picker and the result are handled here. */
@Composable
fun rememberExport(hasPasswords: Boolean): () -> Unit {
    val ctx = LocalContext.current
    val g = ctx.graph
    // All of this survives rotation and the time in Android's own screens, where the app can be closed.
    var asking by rememberSaveable { mutableStateOf(false) }
    var withPasswords by rememberSaveable { mutableStateOf(false) }
    var result by rememberSaveable { mutableStateOf<String?>(null) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        // In the app's scope, since leaving this screen must not leave half a file behind.
        if (uri != null) g.scope.launch {
            result = try {
                g.transfer.exportTo(uri, withPasswords)
                if (withPasswords) "Exported, with passwords. Delete the file once you have imported it." else "Exported."
            } catch (e: Exception) {
                "The export failed: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }
    val unlock = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) pick.launch(g.transfer.fileName(true))
    }

    if (asking) ExportDialog(
        hasPasswords, withPasswords, onChange = { withPasswords = it }, onCancel = { asking = false },
        onExport = {
            asking = false
            // The app never shows a stored password, so this is the one way to read them off an unlocked phone.
            val lock = if (withPasswords) ScreenLock.intent(ctx, "Export passwords", "Confirm that it is you before the passwords go into a file.") else null
            if (lock != null) unlock.launch(lock) else pick.launch(g.transfer.fileName(withPasswords))
        },
    )
    result?.let {
        AlertDialog(
            onDismissRequest = { result = null },
            text = { Text(it) },
            confirmButton = { TextButton(onClick = { result = null }) { Text("OK") } },
        )
    }
    return { withPasswords = false; asking = true }
}

@Composable
private fun ExportDialog(hasPasswords: Boolean, withPasswords: Boolean, onChange: (Boolean) -> Unit, onCancel: () -> Unit, onExport: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Export settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("The file has the app settings, your server addresses and the list of your apps. Upload history and links stay out.")
                if (hasPasswords) SwitchRow("Include passwords", withPasswords, onChange = onChange)
                if (withPasswords) {
                    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Text(
                            "Anyone with this file can read, change and delete everything in your APK folders. The passwords are not encrypted.",
                            Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                } else if (hasPasswords) {
                    Text("Without them, you enter each password again when you import the file.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { TextButton(onClick = onExport) { Text("Export") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
