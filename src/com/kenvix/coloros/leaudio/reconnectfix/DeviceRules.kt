package com.kenvix.coloros.leaudio.reconnectfix

import java.util.UUID

object DeviceRules {
    private fun uuid16(id: Long) = UUID((id shl 32) or 0x1000L, 0x800000805f9b34fbUL.toLong())
    private val leAudio = uuid16(0x184e)
    private val classic = setOf(uuid16(0x1108), uuid16(0x110a), uuid16(0x110b), uuid16(0x110d),
        uuid16(0x111e), uuid16(0x111f), uuid16(0x1131))

    @JvmStatic
    fun isPureLeAudio(type: Int, uuids: Array<out UUID?>?): Boolean {
        if (type != 2 || uuids == null) return false
        var found = false
        for (uuid in uuids) {
            if (uuid == leAudio) found = true
            if (uuid in classic) return false
        }
        return found
    }
}
