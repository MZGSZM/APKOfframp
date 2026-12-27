package com.mzgszm.apkofframp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.mzgszm.apkofframp.graph
import com.mzgszm.apkofframp.system.LocalNetwork
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android 17 asks the user before an app may reach a server at home. The returned function asks if [LocalNetwork]
 * says that a host needs it, and returns whether Offramp may connect.
 */
@Composable
fun rememberLocalNetworkQuestion(): suspend (host: String) -> Boolean {
    val g = LocalContext.current.graph
    var answer by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { answer?.complete(it) }
    return remember(ask) {
        { host ->
            if (!withContext(Dispatchers.IO) { g.localNetwork.blocks(host) }) true
            else {
                val waiting = CompletableDeferred<Boolean>()
                answer = waiting
                ask.launch(LocalNetwork.PERMISSION)
                waiting.await()
            }
        }
    }
}
