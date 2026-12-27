package com.mzgszm.apkofframp

import android.app.Application
import android.content.Context
import androidx.annotation.VisibleForTesting
import com.mzgszm.apkofframp.data.OfframpDb
import com.mzgszm.apkofframp.data.SecretBox
import com.mzgszm.apkofframp.data.SettingsStore
import com.mzgszm.apkofframp.notify.Notifier
import com.mzgszm.apkofframp.system.Extractor
import com.mzgszm.apkofframp.system.InstalledApps
import com.mzgszm.apkofframp.system.LocalNetwork
import com.mzgszm.apkofframp.work.Work
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Everything the app shares, built once. Plain constructor wiring, no DI framework. */
class Graph(context: Context) {
    val app: Context = context.applicationContext
    val db: OfframpDb = OfframpDb.open(app)
    val dao get() = db.dao()
    val settings = SettingsStore(app)
    val secrets = SecretBox()
    val installed = InstalledApps(app)
    val extractor = Extractor(app, installed)
    val localNetwork = LocalNetwork(app)
    val notifier = Notifier(app)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * No logging interceptor on purpose: the PW header must never reach a log.
     * Only UploadTest replaces it, to accept the self-signed certificate of its throwaway server.
     */
    var http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()
        @VisibleForTesting internal set

    val repo = Repo(this)
    val login = DestinationLogin(this)
    val transfer = SettingsTransfer(this)

    private val uploadLocks = ConcurrentHashMap<String, Mutex>()

    /** Held for a whole upload. A replaced job can still be winding down when its replacement starts. */
    fun uploadLock(pkg: String): Mutex = uploadLocks.getOrPut(pkg) { Mutex() }

    /** One extraction at a time, so each sees how much free space the one before it left. */
    val extractLock = Mutex()
}

class OfframpApp : Application() {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = Graph(this)
        graph.notifier.ensureChannels()
        graph.scope.launch {
            Work.schedulePeriodic(this@OfframpApp, graph.settings.current().sweepMinutes)
        }
    }
}

val Context.graph: Graph get() = (applicationContext as OfframpApp).graph
