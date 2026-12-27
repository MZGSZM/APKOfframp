package com.mzgszm.apkofframp.core

import com.mzgszm.apkofframp.core.UploadRules.Step
import org.junit.Assert.assertEquals
import org.junit.Test

class UploadRulesTest {
    private fun next(
        installed: Long = 10, uploaded: Long? = 9, resend: Boolean = false,
        failed: Long? = null, retryAt: Long? = null, now: Long = 1000, byUser: Boolean = false,
    ) = UploadRules.next(installed, uploaded, resend, failed, retryAt, now, byUser)

    @Test fun aNewerVersionUploads() = assertEquals(Step.UPLOAD, next())

    @Test fun theSameVersionDoesNot() = assertEquals(Step.UP_TO_DATE, next(uploaded = 10))

    @Test fun aResendUploadsTheSameVersionAgain() = assertEquals(Step.UPLOAD, next(uploaded = 10, resend = true))

    @Test fun aFailedVersionWaitsForItsTime() {
        assertEquals(Step.HOLD, next(failed = 10, retryAt = 2000))
        assertEquals(Step.UPLOAD, next(failed = 10, retryAt = 2000, now = 2000))
    }

    @Test fun aCancelledOrUnreadableVersionWaitsForTheUser() {
        assertEquals(Step.HOLD, next(failed = 10, retryAt = null, now = Long.MAX_VALUE))
        assertEquals(Step.UPLOAD, next(failed = 10, retryAt = null, byUser = true))
    }

    @Test fun anotherVersionIsNotHeldBack() = assertEquals(Step.UPLOAD, next(installed = 11, failed = 10))

    @Test fun aFailedResendIsHeldAndNotForgotten() {
        // It used to turn into "Up to date" here, and the new destination stayed empty.
        assertEquals(Step.HOLD, next(uploaded = 10, resend = true, failed = 10, retryAt = 2000))
        assertEquals(Step.UPLOAD, next(uploaded = 10, resend = true, failed = 10, retryAt = 2000, byUser = true))
    }
}
