package org.groovedl.server

/** No scheduler. Retained uncertainty requires explicit recovery AND bounded retry timing. */
internal fun retryDue(error:Exception,attempt:Long,now:Long,jitter:Long):Long? {
    need(now>=0&&jitter in 1..10)
    val status=(error as? ResourceHttpFailure)?.status
    val delay=when {
        status==429->maxOf(300,(error as ResourceHttpFailure).retrySeconds?:300)
        error is TransportFailure||status in 500..599&&status!=507->1L shl attempt.toInt().coerceIn(1,8)
        else->return null
    }
    return RetryAfter.add(now,RetryAfter.add(delay,jitter))
}
