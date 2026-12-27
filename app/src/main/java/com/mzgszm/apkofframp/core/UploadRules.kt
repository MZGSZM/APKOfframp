package com.mzgszm.apkofframp.core

/** Decides what to do about one monitored app. No Android in here, so every rule is unit tested. */
object UploadRules {
    /** A failed version is not tried again on its own for this long. Retry skips the wait. */
    const val RETRY_FAILED_MS = 6L * 60 * 60 * 1000

    /** How often a destination that refused the login is tried again. */
    const val RETRY_LOGIN_MS = 60L * 60 * 1000

    /** How long one upload keeps retrying network errors before it counts as failed. */
    const val GIVE_UP_MS = 24L * 60 * 60 * 1000

    enum class Step {
        /** The server has this version. */
        UP_TO_DATE,

        /** This version failed or was cancelled, and it is not time to try again. */
        HOLD,

        UPLOAD,
    }

    /**
     * [resend] asks for the installed version again even though its code was uploaded before,
     * after "Upload now" or a change of destination. [retryAt] null means only the user can restart it.
     */
    fun next(
        installed: Long, uploaded: Long?, resend: Boolean,
        failedVersion: Long?, retryAt: Long?, now: Long, byUser: Boolean,
    ): Step = when {
        !resend && !Naming.shouldUpload(installed, uploaded) -> Step.UP_TO_DATE
        !byUser && failedVersion == installed && (retryAt == null || now < retryAt) -> Step.HOLD
        else -> Step.UPLOAD
    }
}
