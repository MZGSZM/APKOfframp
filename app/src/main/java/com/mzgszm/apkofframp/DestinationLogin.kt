package com.mzgszm.apkofframp

import com.mzgszm.apkofframp.core.UploadRules
import com.mzgszm.apkofframp.core.copyparty.AuthFailedException
import com.mzgszm.apkofframp.data.DestinationEntity
import com.mzgszm.apkofframp.data.waitsForPassword
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Keeps track of destinations that refused the login. Uploads to one stop, so a wrong password is not sent over
 * and over. It is tried again every hour, since a ban or a proxy rule can cause the same reply and then pass.
 */
class DestinationLogin(private val g: Graph) {

    suspend fun refused(d: DestinationEntity) =
        g.dao.setLoginRefused(d.id, System.currentTimeMillis() + UploadRules.RETRY_LOGIN_MS)

    fun message(d: DestinationEntity) =
        if (d.waitsForPassword) "${d.name} still needs its password. Add it in Settings."
        else "${d.name} refused the login. Check the password. Offramp tries again every hour, or tap Retry."

    /** Tries the login now. Returns null when it works again, or what went wrong. */
    suspend fun retry(d: DestinationEntity): String? = if (d.waitsForPassword) message(d) else try {
        withContext(Dispatchers.IO) { g.repo.publisher(g.repo.remoteFor(d)).checkLogin() }
        g.dao.clearLoginRefused(d.id)
        null
    } catch (e: AuthFailedException) {
        refused(d)
        message(d)
    } catch (e: IOException) {
        "${d.name} could not be reached: ${e.message}"
    } catch (e: IllegalArgumentException) {
        e.message ?: "The settings of ${d.name} are not valid"
    }

    /** For the sweep: tries each refused destination whose hour is up. */
    suspend fun retryDue() {
        val now = System.currentTimeMillis()
        for (d in g.dao.destinations()) {
            if (d.authFailed && (d.authRetryAt ?: 0) <= now) retry(d)
        }
    }
}
