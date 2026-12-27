package com.mzgszm.apkofframp.core

/** A kept version's place on the server, as the app records it. */
data class KeptLink(
    val id: Long, val versionCode: Long, val remotePath: String, val url: String, val current: Boolean, val pruned: Boolean,
)

data class LinkUpdate(val id: Long, val remotePath: String, val url: String, val current: Boolean, val pruned: Boolean)

/**
 * Works out how the recorded links change after a publish:
 * the old current versions move into older/ (their link follows the file),
 * pruned versions keep their history entry but lose their link,
 * and the new upload becomes the only current version.
 */
object Ledger {
    /**
     * True when a recorded link points inside [folder] on [remote]: the current file or anything in older/.
     * Rotation only touches that folder, so only those records may change after a publish there.
     * Records from another destination, or from this one before its folder changed, keep their links.
     * Matching on the link rather than the destination ID also covers two destinations for the same folder.
     */
    fun inFolder(remote: RemoteConfig, folder: List<String>, url: String): Boolean {
        val base = remote.url(folder, dir = true)
        if (!url.startsWith(base)) return false
        // Another app folder can sit inside this one when a folder override is used. Its files are not ours to change.
        return '/' !in url.removePrefix(base).removePrefix("older/")
    }

    fun afterPublish(
        remote: RemoteConfig, folder: List<String>, versionCode: Long, existing: List<KeptLink>, result: PublishResult,
    ): List<LinkUpdate> {
        val moved = result.archived.associate { a ->
            Naming.vpath(folder + a.fromName) to a.toPath
        }
        val pruned = result.pruned.map { Naming.vpath(it) }.toSet()
        val currentPath = Naming.vpath(result.currentPath)
        val out = mutableListOf<LinkUpdate>()
        for (k in existing) {
            if (k.pruned) continue
            // Nothing was sent because this very file is already the current one. It stays current.
            if (k.current && result.alreadyPresent && k.versionCode == versionCode && k.remotePath == currentPath) continue
            var path = k.remotePath
            var url = k.url
            var gone = false
            if (k.current) {
                val to = moved[k.remotePath]
                if (to != null) {
                    path = Naming.vpath(to)
                    url = remote.url(to)
                } else {
                    // Its old path now holds the new version. Keeping the link would hand out the wrong APK.
                    gone = true
                }
            }
            // An earlier attempt may have pruned files and stopped before it was recorded.
            val missing = !k.current && result.kept != null && path !in result.kept && path != currentPath
            val isPruned = gone || missing || path in pruned
            if (isPruned) url = ""
            if (path != k.remotePath || url != k.url || k.current || isPruned) {
                out += LinkUpdate(k.id, path, url, current = false, pruned = isPruned)
            }
        }
        return out
    }
}
