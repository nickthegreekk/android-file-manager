package com.nikosm.filemanager.fs

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException

class FsErrorTest {
    @Test fun timeoutIsRecognisedThroughCauses() {
        assertTrue(SocketTimeoutException("Read timed out").isTimeout())
        assertTrue(IOException("wrapped", TimeoutException("timeout")).isTimeout())
        assertFalse(IOException("connection refused").isTimeout())
        assertFalse(RuntimeException("vault locked").isTimeout())
    }

    @Test fun timeoutExceptionHasAClearMessage() {
        val e = FsException.Timeout(FsPath.of("movies"))
        assertTrue(e.message.orEmpty().contains("timed out"))
    }
}
