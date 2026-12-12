package com.baystudio.droide.ui

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Readable failure reason for UI text: specific messages stay, common causes get a plain explanation. */
internal fun Throwable.userMessage(): String = userMessage(this, 0)

private fun userMessage(failure: Throwable, depth: Int): String {
    friendlyReason(failure)?.let { return it }
    failure.message?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val cause = failure.cause
    if (cause != null && cause !== failure && depth < 8) return userMessage(cause, depth + 1)
    return "Unexpected error (${failure::class.java.simpleName}). Please try again."
}

private fun friendlyReason(failure: Throwable): String? {
    val detail = failure.message.orEmpty()
    return when {
        failure is UnknownHostException -> "Cannot reach ${detail.ifBlank { "the server" }}. Check your internet connection and try again."
        failure is SocketTimeoutException -> "The connection timed out. Check your network and try again."
        failure is ConnectException -> "Could not connect to the server. Check that it is running and reachable, then try again."
        failure is SSLException -> "A secure connection could not be established. Check your network and the device date and time."
        failure is OutOfMemoryError -> "Not enough memory to finish this action. Close large files or other apps and try again."
        detail.contains("ENOSPC") || detail.contains("No space left on device", ignoreCase = true) ->
            "Not enough free storage on this device. Free some space and try again."
        else -> null
    }
}
