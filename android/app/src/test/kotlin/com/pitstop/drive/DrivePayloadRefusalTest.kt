package com.pitstop.drive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivePayloadRefusalTest {
    @Test fun `only errors about the drive itself take it out of the queue`() {
        for (code in listOf(400, 413, 422)) assertTrue("$code", isDrivePayloadRefusal(code))
    }

    @Test fun `setup and temporary errors keep the drive queued`() {
        for (code in listOf(401, 403, 404, 405, 408, 409, 429, 500, 502, 503)) {
            assertFalse("$code", isDrivePayloadRefusal(code))
        }
    }
}
