package local.workspace.bridge

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.io.InputStream
import java.io.OutputStream

internal object AndroidAudio {
    private const val RATE = 48000
    private const val FORMAT = AudioFormat.ENCODING_PCM_16BIT
    private const val QUANTUM = 1920

    fun play(input: InputStream, allowed: () -> Boolean) {
        val channels = AudioFormat.CHANNEL_OUT_STEREO
        val capacity = AudioTrack.getMinBufferSize(RATE, channels, FORMAT)
        check(capacity > 0) { "Android stereo PCM is unavailable" }
        val buffer = ByteArray(QUANTUM * 2)
        var count = input.readNBytes(buffer, 0, buffer.size)
        if (count < 4 || !allowed()) return
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(channels)
                .setEncoding(FORMAT).build())
            .setBufferSizeInBytes(maxOf(capacity, QUANTUM * 4))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED)
            track.play()
            while (count >= 4 && allowed()) {
                val frames = count - count % 4
                var offset = 0
                while (offset < frames && allowed()) {
                    val written = track.write(buffer, offset, frames - offset, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) return
                    offset += written
                }
                count = input.readNBytes(buffer, 0, buffer.size)
            }
        } finally {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
            track.flush()
            track.release()
        }
    }

    @SuppressLint("MissingPermission")
    fun capture(output: OutputStream, allowed: () -> Boolean) {
        val channels = AudioFormat.CHANNEL_IN_MONO
        val capacity = AudioRecord.getMinBufferSize(RATE, channels, FORMAT)
        check(capacity > 0) { "Android mono PCM is unavailable" }
        val record = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(channels)
                .setEncoding(FORMAT).build())
            .setBufferSizeInBytes(maxOf(capacity, QUANTUM * 4)).build()
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED)
            if (!allowed()) return
            record.startRecording()
            val buffer = ByteArray(QUANTUM)
            while (allowed()) {
                val count = record.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                if (count <= 0) return
                output.write(buffer, 0, count)
            }
        } finally {
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
            record.release()
        }
    }
}
