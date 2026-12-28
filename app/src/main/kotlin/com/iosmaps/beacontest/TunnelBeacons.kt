package com.iosmaps.beacontest

import android.os.ParcelUuid
import org.json.JSONObject

/**
 * The Bluetooth beacons on tunnel walls (Waze Beacons). They send Eddystone UID frames as service data of 0xFEAA:
 * 0x00, transmit power, a 10-byte name shared by all of them, a 6-byte number of their own, 2 empty bytes.
 */
object TunnelBeacons {
    val SERVICE: ParcelUuid = ParcelUuid.fromString("0000feaa-0000-1000-8000-00805f9b34fb")
    private val NAME = byteArrayOf(0xED.toByte(), 0xE5.toByte(), 0xA7.toByte(), 0xB1.toByte(), 0x98.toByte(), 0x6E, 0x2B, 0xE4.toByte(), 0xCA.toByte(), 0x5A)

    class Place(val number: Long, val lat: Double, val lng: Double)

    /** The number in a frame, or null when it is not from a tunnel beacon. */
    fun number(frame: ByteArray?): Long? {
        if (frame == null || frame.size < 18 || frame[0] != 0.toByte()) return null
        for (i in NAME.indices) if (frame[2 + i] != NAME[i]) return null
        var n = 0L
        for (i in 12 until 18) n = (n shl 8) or (frame[i].toLong() and 0xFF)
        return n
    }

    /** The frame a beacon with this number sends. */
    fun frame(number: Long): ByteArray {
        val f = ByteArray(20)
        f[1] = -20
        NAME.copyInto(f, 2)
        for (i in 0 until 6) f[17 - i] = (number shr (8 * i)).toByte()
        return f
    }

    /** tunnel-beacons.json: {"format":1,"beacons":[[number, lat, lng, source], ...]}. */
    fun read(json: String): List<Place> {
        val o = JSONObject(json)
        require(o.getInt("format") == 1) { "unknown beacon file format" }
        val a = o.getJSONArray("beacons")
        return List(a.length()) { i -> a.getJSONArray(i).let { Place(it.getLong(0), it.getDouble(1), it.getDouble(2)) } }
    }
}
