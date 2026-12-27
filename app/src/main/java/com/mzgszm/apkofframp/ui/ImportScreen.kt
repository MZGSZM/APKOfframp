package com.mzgszm.apkofframp.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.mzgszm.apkofframp.ImportPlan
import com.mzgszm.apkofframp.R
import com.mzgszm.apkofframp.core.RemoteConfig
import com.mzgszm.apkofframp.count
import com.mzgszm.apkofframp.graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** Pick a file, look at what is in it, then import it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(onBack: () -> Unit) {
    val g = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    // Only the address of the file and the result survive rotation. What is in the file, and any password typed
    // here, would end up in the saved state on disk, so the file is read again instead.
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var summary by rememberSaveable { mutableStateOf<String?>(null) }
    var picks by remember { mutableIntStateOf(0) }
    var plan by remember { mutableStateOf<ImportPlan?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val passwords = remember(plan) {
        plan?.destinations.orEmpty().filter { it.asksForPassword }.associate { it.from.id to TextFieldState() }
    }

    // Any type, since file apps do not agree on what a .json file is.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) { picked = uri.toString(); picks++ }
    }
    LaunchedEffect(picked, picks) {
        val uri = picked ?: return@LaunchedEffect
        plan = null
        error = null
        try {
            plan = g.transfer.plan(g.transfer.readFrom(uri.toUri()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "The file could not be read"
        }
    }

    val mayReach = rememberLocalNetworkQuestion()
    val import: (ImportPlan) -> Unit = { p ->
        val typed = passwords.mapValues { it.value.text.toString() }
        scope.launch {
            busy = true
            error = null
            try {
                // One permission covers every server, so one question is enough. A no still imports: those uploads say what is wrong.
                for (d in p.file.destinations) if (!mayReach(RemoteConfig(d.baseUrl, null, RemoteConfig.MIN_REQUEST_BYTES).host)) break
                // In the app's scope, since leaving this screen must not stop it halfway.
                summary = g.scope.async {
                    val done = g.transfer.import(p.file, typed)
                    g.scope.launch { g.transfer.start(done) }
                    done.summary()
                }.await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "The import failed: ${e.message ?: e.javaClass.simpleName}"
            }
            busy = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Import settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), "Back") } },
            )
        },
    ) { inner ->
        val modifier = Modifier.fillMaxSize().padding(inner).consumeWindowInsets(inner).imePadding()
        val shown = plan
        val done = summary
        when {
            done != null -> Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(done)
                Button(onClick = onBack) { Text("Done") }
            }
            shown != null -> Column(modifier) {
                ImportPreview(shown, passwords, Modifier.weight(1f))
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = { import(shown) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        if (busy) CircularProgressIndicator() else Text("Import")
                    }
                }
            }
            else -> Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Pick a file made with Export settings. You see what is in it before anything changes.")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }) { Text("Choose a file") }
            }
        }
    }
}

/** Every address and app in the file, since one from somebody else could send the apps to their server. */
@Composable
fun ImportPreview(plan: ImportPlan, passwords: Map<Int, TextFieldState>, modifier: Modifier = Modifier) {
    val file = plan.file
    val names = file.destinations.associate { it.id to it.name }
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Check the addresses. After the import, your apps are uploaded to these servers.", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "The app settings are replaced with the ones in the file" + (file.exported?.let { ", from ${it.take(10)}" } ?: "") +
                        ". Destinations and apps that are only on this phone stay as they are.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item { Section(count(file.destinations.size, "destination")) }
        items(plan.destinations, key = { "d${it.from.id}" }) { p ->
            Column {
                ListItem(
                    overlineContent = { Text(if (p.existing == null) "New" else "Already here, gets updated") },
                    supportingContent = { Text(p.from.baseUrl) },
                ) { Text(p.from.name + if (p.from.isDefault) "  ·  default" else "") }
                passwords[p.from.id]?.let { state ->
                    OutlinedSecureTextField(
                        state = state,
                        label = { Text("Password for ${p.from.name}") },
                        supportingText = { Text("Not in the file. You can also add it later in Settings.") },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    )
                }
            }
        }
        item { Section(count(file.apps.size, "app")) }
        items(file.apps, key = { it.packageName }) { a ->
            ListItem(
                leadingContent = { AppIcon(a.packageName) },
                overlineContent = { Text((if (a.packageName in plan.knownApps) "Already here, gets updated" else "New") + if (a.enabled) "" else "  ·  off") },
                supportingContent = {
                    Text(a.packageName + "\nTo " + (a.destination?.let { names[it] } ?: "the default destination") + (a.folder?.let { ", folder $it" } ?: ""))
                },
            ) { Text(a.name.ifBlank { a.packageName }) }
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}
