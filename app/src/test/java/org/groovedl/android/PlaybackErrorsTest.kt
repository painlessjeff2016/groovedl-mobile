package org.groovedl.android

import androidx.media3.common.PlaybackException
import org.junit.Assert.*
import org.junit.Test

class PlaybackErrorsTest {
    @Test fun providerReasonsArePreservedInsteadOfAContextlessIoCode() {
        val reason="Eclipse/Tido denied access. Import an updated login and check addon access."
        val prepared=StreamPreparationException(PlaybackErrors.preparation(UserError(reason)))
        assertEquals(reason,PlaybackErrors.explain(PlaybackException("Source error",prepared,PlaybackException.ERROR_CODE_IO_UNSPECIFIED)))
    }
    @Test fun arbitraryExceptionMessagesCannotLeakSignedUrls() {
        val message=PlaybackErrors.preparation(IllegalStateException("https://private.example/stream?token=secret"))
        assertFalse(message.contains("https://"));assertFalse(message.contains("secret"))
        val error=PlaybackException("https://private.example/stream?token=secret",RuntimeException("secret"),PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        assertFalse(PlaybackErrors.explain(error).contains("secret"))
    }
    @Test fun timeoutAndNetworkErrorsAreActionable() {
        assertTrue(PlaybackErrors.preparation(java.net.SocketTimeoutException()).contains("timed out"))
        assertTrue(PlaybackErrors.preparation(java.net.UnknownHostException()).contains("internet"))
    }
}
