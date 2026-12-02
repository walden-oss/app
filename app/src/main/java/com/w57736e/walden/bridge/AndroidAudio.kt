package com.w57736e.walden.bridge

import com.w57736e.walden.R
import com.w57736e.walden.tr

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.io.InputStream
import java.io.OutputStream

internal object AudioRoutes {
    val mediaAttributes: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

    fun outputs(context: Context) = devices(context, AudioManager.GET_DEVICES_OUTPUTS)
    fun inputs(context: Context) = devices(context, AudioManager.GET_DEVICES_INPUTS)
    fun defaultMediaOutputs(context: Context): List<AudioDeviceInfo> =
        runCatching { context.getSystemService(AudioManager::class.java).getAudioDevicesForAttributes(mediaAttributes) }
            .getOrDefault(emptyList())

    private fun devices(context: Context, flags: Int) =
        context.getSystemService(AudioManager::class.java).getDevices(flags).sortedBy { it.id }

    fun label(device: AudioDeviceInfo): String = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> tr(R.string.text_built_in_speaker)
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> tr(R.string.text_built_in_speaker_safe_route)
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> tr(R.string.text_built_in_microphone_1, device.id)
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> tr(R.string.text_earpiece)
        else -> (device.productName?.toString()?.filterNot(Char::isISOControl)?.take(60))
            .orEmpty().ifEmpty { tr(R.string.text_android_audio_device) } + " (${device.id})"
    }
}

internal class AndroidAudio(private val context: Context) {
    fun play(input: InputStream, route: Int, allowed: () -> Boolean) {
        val channels = AudioFormat.CHANNEL_OUT_STEREO
        val capacity = AudioTrack.getMinBufferSize(RATE, channels, FORMAT)
        check(capacity > 0) { "Android stereo PCM is unavailable" }
        val device = if (route == 0) null else AudioRoutes.outputs(context).firstOrNull { it.id == route }
            ?: error("Selected audio output disconnected")
        val buffer = ByteArray(QUANTUM * 2)
        var count = input.readNBytes(buffer, 0, buffer.size)
        if (count < 4 || !allowed()) return
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioRoutes.mediaAttributes)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(channels)
                .setEncoding(FORMAT).build())
            .setBufferSizeInBytes(maxOf(capacity, QUANTUM * 4))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        var framesWritten = 0L
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED)
            track.startThresholdInFrames = minOf(track.startThresholdInFrames, 256)
            if (device != null) check(track.setPreferredDevice(device)) { "Android rejected selected audio output" }
            track.play()
            if (device != null) {
                // Start routing with silence so an unavailable preference never plays
                // the guest's first samples through the system fallback route.
                val silent = ByteArray(track.startThresholdInFrames * 4)
                val written = track.write(silent, 0, silent.size, AudioTrack.WRITE_BLOCKING)
                check(written == silent.size) { "Audio output did not start" }
                framesWritten += written / 4
                val deadline = SystemClock.elapsedRealtime() + 300
                while (allowed() && routed(track).isEmpty() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(5)
                check(allowed() && device.id in routed(track)) { "Android is routing to a different output" }
            }
            while (count >= 4 && allowed()) {
                if (device != null && device.id !in routed(track)) break
                val frames = count - count % 4
                var offset = 0
                while (offset < frames && allowed()) {
                    val written = track.write(buffer, offset, frames - offset, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) return
                    offset += written
                    framesWritten += written / 4
                }
                count = input.readNBytes(buffer, 0, buffer.size)
            }
            val deadline = SystemClock.elapsedRealtime() + 450
            while (allowed() && played(track) < framesWritten && SystemClock.elapsedRealtime() < deadline) Thread.sleep(5)
            Log.i(TAG, "Stereo output route=${routed(track)} queued=$framesWritten consumed=${played(track)} frames")
        } finally {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
            track.flush()
            track.release()
        }
    }

    @SuppressLint("MissingPermission")
    fun capture(output: OutputStream, route: Int, allowed: () -> Boolean) {
        val channels = AudioFormat.CHANNEL_IN_MONO
        val capacity = AudioRecord.getMinBufferSize(RATE, channels, FORMAT)
        check(capacity > 0) { "Android mono PCM is unavailable" }
        val device = if (route == 0) null else AudioRoutes.inputs(context).firstOrNull { it.id == route }
            ?: error("Selected microphone disconnected")
        val record = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(channels)
                .setEncoding(FORMAT).build())
            .setBufferSizeInBytes(maxOf(capacity, QUANTUM * 4)).build()
        var frames = 0L
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED)
            if (!allowed()) return
            if (device != null) check(record.setPreferredDevice(device)) { "Android rejected selected microphone" }
            record.startRecording()
            val buffer = ByteArray(QUANTUM)
            while (allowed()) {
                val count = record.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                if (count <= 0 || !allowed()) return
                if (device != null && record.routedDevice?.id != device.id) break
                frames += count / 2
                output.write(buffer, 0, count)
            }
        } finally {
            Log.i(TAG, "Mono input route=${record.routedDevice?.id} silenced=${record.activeRecordingConfiguration?.isClientSilenced} frames=$frames")
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
            record.release()
        }
    }

    private fun played(track: AudioTrack) = Integer.toUnsignedLong(track.playbackHeadPosition)
    private fun routed(track: AudioTrack) = if (Build.VERSION.SDK_INT >= 36) track.routedDevices.map { it.id }
        else listOfNotNull(track.routedDevice?.id)

    companion object {
        private const val RATE = 48000
        private const val FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val QUANTUM = 1920
        private const val TAG = "WorkspaceAudio"
    }
}
