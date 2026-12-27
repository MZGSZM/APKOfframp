package com.mzgszm.apkofframp.core.copyparty

import java.io.IOException

/** Any copyparty reply at or above 400 that is not handled more specifically. */
open class CopypartyException(val code: Int, val op: String, body: String) :
    IOException("$op failed: HTTP $code ${body.take(200).replace(Regex("<[^>]*>"), "").trim()}") {

    /** The server or a proxy is busy or broken right now, as opposed to refusing this request. */
    val temporary: Boolean get() = code == 408 || code == 425 || code == 429 || code >= 500

    val loginRefused: Boolean get() = code == 401 || code == 403
}

/** HTTP 413. Usually a reverse proxy with a lower limit than the destination's setting. */
class RequestTooLargeException(bytes: Long, body: String) : CopypartyException(
    413, "Upload", "for a request of ${bytes / 1024} KiB. Lower Maximum request size for this destination. $body",
)

/** The server answered with a redirect. Following it would hand the password to whatever is at the other end. */
class RedirectException(val code: Int, target: String) : IOException(
    "The server answered with a redirect (HTTP $code) to $target. Use the final address as the base URL, " +
        "and keep login pages off this path."
)

/** A reply that copyparty would not send, such as a login page or an empty object from a proxy. */
class UnexpectedReplyException(op: String) :
    IOException("$op: the reply did not come from copyparty. Something in front of it may have answered instead.")

/** Login failed or the account cannot read the destination. Stops uploads to that destination. */
class AuthFailedException(message: String) : IOException(message)

/** One or more required folder permissions are missing. Letters are copyparty's: r, w, m, d. */
class PermissionMissingException(val missing: List<String>) :
    IOException("Missing copyparty permission: ${missing.joinToString(", ")}")

/**
 * The server asked the client to wait and ask again (HTTP 422, busy source file).
 * [partialAt] is set when it holds an unfinished upload of the same content under another path.
 */
class RecheckException(message: String, val partialAt: List<String>? = null) : IOException(message)

/** The server refuses a second copy of a file it already has (HTTP 409, the nodupe setting). */
class FileExistsException(message: String) : IOException(message)

/** Sending this file in pieces would damage it on the server. See Up2kUploader. */
class UnsafeSplitException(message: String) : IOException(message)

/** The uploaded file does not match what was sent. */
class VerifyFailedException(message: String) : IOException(message)
