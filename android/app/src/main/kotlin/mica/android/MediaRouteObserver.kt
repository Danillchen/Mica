package mica.android

import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/** Observes Android's local outputs only; never selects an output or requests audio focus. */
internal class MediaRouteObserver(private val audio: AudioManager, private val attributes: AudioAttributes) {
    fun privateOutputIds(): Set<Int> {
        val anticipated = if (Build.VERSION.SDK_INT >= 33) try {
            audio.getAudioDevicesForAttributes(attributes)
        } catch (_: RuntimeException) { emptyList() } else emptyList()
        // Android 26–32 exposes connected outputs, not the exact anticipated media route.
        val outputs = anticipated.ifEmpty {
            try { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).asList() }
            catch (_: RuntimeException) { emptyList() }
        }
        return outputs.filterToPrivateIds()
    }

    fun observeRemovals(onRemoved: (Set<Int>) -> Unit): () -> Unit {
        var registered = true
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (!registered) return
                val removed = removedDevices.asList().filterToPrivateIds()
                if (removed.isNotEmpty()) onRemoved(removed)
            }
        }
        try { audio.registerAudioDeviceCallback(callback, null) } // A null handler targets the main looper.
        catch (_: RuntimeException) { registered = false }
        return {
            if (registered) {
                registered = false
                runCatching { audio.unregisterAudioDeviceCallback(callback) }
            }
        }
    }

    private fun List<AudioDeviceInfo>.filterToPrivateIds(): Set<Int> = asSequence()
        .filter { it.isSink && when (it.type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID -> true
            else -> false
        } }
        .map(AudioDeviceInfo::getId).toSet()
}
