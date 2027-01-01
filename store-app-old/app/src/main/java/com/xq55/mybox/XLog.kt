package com.xq55.mybox

import android.util.Log

/**
 * The store's only logger. Logs stay on the phone (logcat) and are never sent anywhere.
 * Callers give the operation and screen, never personal data.
 */
object XLog {
    private const val TAG = "XQ55Store"

    fun d(message: String) = Log.d(TAG, message)
    fun i(message: String) = Log.i(TAG, message)
    fun w(message: String, e: Throwable? = null) = Log.w(TAG, message, e)
}
