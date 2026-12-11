package com.multiout.live

import android.media.AudioDeviceInfo
import android.media.AudioDeviceInfo.*
import android.media.AudioManager

data class Route(val device: AudioDeviceInfo?, val channel: Int)

object AudioRouting {
    private val allowed = setOf(
        TYPE_BUILTIN_SPEAKER, TYPE_WIRED_HEADPHONES, TYPE_WIRED_HEADSET, TYPE_USB_DEVICE, TYPE_USB_HEADSET,
        TYPE_BLUETOOTH_A2DP, TYPE_HDMI, TYPE_LINE_ANALOG, TYPE_LINE_DIGITAL, TYPE_AUX_LINE, TYPE_HEARING_AID, TYPE_DOCK
    )

    fun isUsb(d: AudioDeviceInfo) = d.type == TYPE_USB_DEVICE || d.type == TYPE_USB_HEADSET
    fun maxChannels(d: AudioDeviceInfo): Int = d.channelCounts.maxOrNull() ?: 2

    fun outputs(am: AudioManager): List<AudioDeviceInfo> =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in allowed }
            .sortedWith(compareByDescending<AudioDeviceInfo> { isUsb(it) }.thenBy { it.id })

    fun typeName(t: Int) = when (t) {
        TYPE_BUILTIN_SPEAKER -> "Parlante interno"
        TYPE_WIRED_HEADPHONES, TYPE_WIRED_HEADSET -> "Auriculares"
        TYPE_USB_DEVICE, TYPE_USB_HEADSET -> "USB"
        TYPE_BLUETOOTH_A2DP -> "Bluetooth"
        TYPE_HDMI -> "HDMI"
        TYPE_LINE_ANALOG, TYPE_LINE_DIGITAL, TYPE_AUX_LINE -> "Línea"
        else -> "Otro"
    }

    fun label(d: AudioDeviceInfo) = "${d.productName} · ${typeName(d.type)} · ${maxChannels(d)}ch"
    fun ref(d: AudioDeviceInfo, ch: Int) = DeviceRef(d.id, d.type, d.productName.toString(), ch)

    fun resolve(r: DeviceRef, devs: List<AudioDeviceInfo>): AudioDeviceInfo? =
        devs.firstOrNull { it.id == r.id && it.type == r.type }
            ?: devs.firstOrNull { it.type == r.type && it.productName.toString() == r.name }

    /** Asigna cada track a una salida distinta cuando es posible. */
    fun autoAssign(devs: List<AudioDeviceInfo>): Map<Slot, DeviceRef?> {
        if (devs.isEmpty()) return Slot.values().associateWith<Slot, DeviceRef?> { null }
        val multi = devs.firstOrNull { isUsb(it) && maxChannels(it) >= 4 }
        if (multi != null) return mapOf(
            Slot.STEREO to ref(multi, 0), Slot.MONO1 to ref(multi, 2), Slot.MONO2 to ref(multi, 3)
        )
        val a = devs[0]; val b = devs.getOrElse(1) { a }; val c = devs.getOrElse(2) { b }
        return mapOf(Slot.STEREO to ref(a, 0), Slot.MONO1 to ref(b, 0), Slot.MONO2 to ref(c, 0))
    }
}
