package org.groovedl.android

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Only deliberately safe messages cross into controllers; arbitrary exception text can contain signed URLs. */
class StreamPreparationException(message:String):IOException(message)
@UnstableApi
object PlaybackErrors {
    fun preparation(error:Exception):String=when(error) {
        is UserError->error.message?:"Tido could not prepare this track."
        is SocketTimeoutException->"Tido audio preparation timed out. Check your connection and try Play again."
        is UnknownHostException->"Could not reach the audio server. Check your internet connection."
        is SSLException->"A secure audio connection could not be established. Check your device's date/time and connection."
        else->"Could not prepare Tido audio. Check your connection, account and audio quality."
    }
    fun explain(error:PlaybackException):String {
        var cause:Throwable?=error
        repeat(12) {
            when(val value=cause) {
                is StreamPreparationException->return value.message.orEmpty()
                is HttpDataSource.InvalidResponseCodeException->return "Audio server returned HTTP ${value.responseCode}. Try Play again or select another audio quality."
                is SocketTimeoutException->return preparation(value)
                is UnknownHostException->return preparation(value)
                is SSLException->return preparation(value)
            }
            cause=cause?.cause
        }
        return "Playback failed (${error.errorCodeName}). Check your connection, account or audio quality."
    }
}
