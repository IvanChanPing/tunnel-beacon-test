package com.iosmaps.beacontest

import android.os.Build
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Sends log lines to the address given when the app was built; at most 200 wait, the oldest go first. */
object BoxLog {
    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(200), ThreadPoolExecutor.DiscardOldestPolicy())

    fun line(text: String) {
        android.util.Log.i("BeaconTest", text)
        if (BuildConfig.LOG_URL.isEmpty()) return
        val at = System.currentTimeMillis()
        worker.execute {
            try {
                val c = URL(BuildConfig.LOG_URL).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 5000; c.readTimeout = 5000
                c.setRequestProperty("X-Device", Build.MODEL)
                c.outputStream.use { it.write("$at ${text.take(500)}\n".toByteArray()) }
                c.responseCode
                c.disconnect()
            } catch (e: java.io.IOException) {
                android.util.Log.w("BeaconTest", "log not sent: $e")
            }
        }
    }
}
