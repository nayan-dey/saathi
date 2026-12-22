package com.yumelabs.saathi

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Microphone in (16 kHz mono PCM, in 100 ms pieces) and speaker out (24 kHz mono PCM).
 * The phone is put in "call" audio mode so its echo canceller keeps Saathi's own voice
 * out of the microphone.
 */
class AudioIo(context: Context) {
    private val manager: AudioManager = context.getSystemService(AudioManager::class.java)
    private val queue = LinkedBlockingQueue<ByteArray>()

    /** Goes up on every interruption, so speech queued before it is thrown away. */
    private val epoch = AtomicInteger(0)

    @Volatile private var running = false
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var echoCanceller: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var micThread: Thread? = null
    private var speakerThread: Thread? = null
    private var previousMode = AudioManager.MODE_NORMAL

    @SuppressLint("MissingPermission") // The caller checks RECORD_AUDIO before starting a session.
    fun start(onMic: (ByteArray) -> Unit): Boolean {
        if (running) return true
        val minRecord = AudioRecord.getMinBufferSize(MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val minTrack = AudioTrack.getMinBufferSize(SPEAKER_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minRecord <= 0 || minTrack <= 0) return false

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MIC_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minRecord, MIC_CHUNK_BYTES * 4),
            )
        } catch (_: Exception) {
            return false
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return false
        }

        val player = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SPEAKER_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minTrack, SPEAKER_RATE)) // at least half a second
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            recorder.release()
            return false
        }
        if (player.state != AudioTrack.STATE_INITIALIZED) {
            player.release()
            recorder.release()
            return false
        }

        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceller = runCatching { AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true } }.getOrNull()
        }
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = runCatching { NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true } }.getOrNull()
        }
        routeToSpeaker()

        try {
            player.play()
            recorder.startRecording()
        } catch (_: Exception) {
            player.release()
            recorder.release()
            restoreRouting()
            return false
        }
        record = recorder
        track = player
        running = true

        micThread = thread(name = "saathi-mic", isDaemon = true) {
            val buffer = ByteArray(MIC_CHUNK_BYTES)
            while (running) {
                val read = try {
                    recorder.read(buffer, 0, buffer.size)
                } catch (_: Exception) {
                    -1
                }
                if (read > 0) onMic(buffer.copyOf(read)) else if (read < 0) break
            }
        }
        speakerThread = thread(name = "saathi-speaker", isDaemon = true) {
            while (running) {
                val before = epoch.get()
                val chunk: ByteArray? = try {
                    queue.poll(200, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    null
                }
                if (chunk == null || epoch.get() != before) continue
                try {
                    player.write(chunk, 0, chunk.size)
                } catch (_: Exception) {
                    break
                }
            }
        }
        return true
    }

    fun play(pcm: ByteArray) {
        if (running && pcm.isNotEmpty()) queue.offer(pcm)
    }

    /** The user started talking over Saathi: drop everything that has not been played yet. */
    fun interrupt() {
        epoch.incrementAndGet()
        queue.clear()
        val player = track ?: return
        runCatching {
            player.pause()
            player.flush()
            player.play()
        }
    }

    fun stop() {
        if (!running) return
        running = false
        epoch.incrementAndGet()
        queue.clear()
        runCatching { record?.stop() }
        runCatching { track?.pause() }
        runCatching { micThread?.join(500) }
        runCatching { speakerThread?.join(500) }
        runCatching { echoCanceller?.release() }
        runCatching { noiseSuppressor?.release() }
        runCatching { record?.release() }
        runCatching { track?.release() }
        record = null
        track = null
        echoCanceller = null
        noiseSuppressor = null
        micThread = null
        speakerThread = null
        restoreRouting()
    }

    private fun routeToSpeaker() {
        runCatching {
            previousMode = manager.mode
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                manager.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.let { manager.setCommunicationDevice(it) }
            } else {
                @Suppress("DEPRECATION")
                manager.isSpeakerphoneOn = true
            }
        }
    }

    private fun restoreRouting() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                manager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                manager.isSpeakerphoneOn = false
            }
            manager.mode = previousMode
        }
    }

    companion object {
        const val MIC_RATE = 16_000
        const val SPEAKER_RATE = 24_000
        private const val MIC_CHUNK_BYTES = 3_200 // 100 ms of 16-bit mono at 16 kHz
    }
}
