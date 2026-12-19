package dev.vision.meet.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.os.SystemClock
import dev.vision.meet.Recorder
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

class MicRecorder(context: Context) : Recorder {
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    private var active: Capture? = null
    private var closed = false

    @Synchronized
    override fun start(
        file: File,
        onAudio: (ShortArray) -> Unit,
        onLevel: (Float) -> Unit,
        onEvent: (String, Boolean) -> Unit,
    ) {
        check(!closed && active == null) { "Recorder unavailable" }
        val sink = PcmSink(file)
        val record = try {
            openMicrophone()
        } catch (error: Exception) {
            sink.close()
            throw error
        }
        val capture = Capture(record, sink, onAudio, onLevel, onEvent)
        try {
            capture.start()
            active = capture
        } catch (error: Throwable) {
            record.release()
            sink.close()
            throw error
        }
    }

    // The caller checks RECORD_AUDIO and starts a microphone foreground service first.
    @SuppressLint("MissingPermission")
    private fun openMicrophone(): AudioRecord {
        val minimum = AudioRecord.getMinBufferSize(
            Pcm16.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        check(minimum > 0) { "This input cannot supply 16 kHz mono audio." }
        val format = AudioFormat.Builder()
            .setSampleRate(Pcm16.RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        val supportsRaw = audioManager?.getProperty(
            AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED,
        ) == "true"
        val sources = if (supportsRaw) {
            intArrayOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.MIC)
        } else intArrayOf(MediaRecorder.AudioSource.MIC)
        for (source in sources) {
            val mic = try {
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(maxOf(minimum * 2, Pcm16.BYTES_PER_SECOND / 2))
                    .build()
            } catch (_: UnsupportedOperationException) {
                continue
            }
            if (mic.state == AudioRecord.STATE_INITIALIZED && mic.sampleRate == Pcm16.RATE) {
                return mic
            }
            mic.release()
        }
        error("Cannot open the microphone. Check permission and try again.")
    }

    override fun stop() {
        val session = synchronized(this) { active } ?: return
        session.stopAndDrain()
        synchronized(this) { if (active === session) active = null }
    }

    override fun close() {
        synchronized(this) { closed = true }
        stop()
    }

    private class Capture(
        private val record: AudioRecord,
        private val sink: PcmSink,
        private val onAudio: (ShortArray) -> Unit,
        private val onLevel: (Float) -> Unit,
        private val onEvent: (String, Boolean) -> Unit,
    ) {
        private val frames = FrameQueue()
        private val warnings = ConcurrentLinkedQueue<String>()
        private val failure = AtomicReference<String?>(null)
        @Volatile private var stopping = false
        private val reader = Thread(::readMicrophone, "minutes-microphone")
        private val writer = Thread(::writeRecording, "minutes-pcm-writer")
        private var route: Int? = null
        private var silenced = false

        fun start() {
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "Microphone did not start. Check for another active recording."
            }
            reader.start()
            try {
                writer.start()
            } catch (error: Throwable) {
                stopping = true
                reader.join()
                throw error
            }
        }

        fun stopAndDrain() {
            stopping = true
            if (Thread.currentThread() != writer) writer.join()
        }

        private fun readMicrophone() {
            var buffer = ShortArray(Pcm16.SAMPLES_PER_FRAME)
            var filled = 0
            try {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                var lastRead = SystemClock.elapsedRealtime()
                var nextHealthCheck = 0L
                while (!stopping) {
                    val now = SystemClock.elapsedRealtime()
                    if (now >= nextHealthCheck) {
                        checkInput()
                        nextHealthCheck = now + 250
                    }
                    // Do not let a dead or disconnected input block Stop indefinitely.
                    val count = record.read(
                        buffer, filled, buffer.size - filled, AudioRecord.READ_NON_BLOCKING,
                    )
                    if (count < 0 || (count == 0 && now - lastRead >= 2_000)) {
                        failure.set("Microphone disconnected or stalled. Recording interrupted.")
                        break
                    }
                    if (count == 0) {
                        Thread.sleep(5)
                        continue
                    }
                    if (now - lastRead >= 500) warnings.add("Microphone delayed. Check this interval.")
                    lastRead = now
                    filled += count
                    if (filled == buffer.size) {
                        filled = 0
                        if (!frames.offer(buffer)) {
                            failure.set("Storage cannot keep up. Recording stopped to protect saved audio.")
                            break
                        }
                        buffer = ShortArray(Pcm16.SAMPLES_PER_FRAME)
                    }
                }
            } catch (_: Exception) {
                failure.set("Microphone stopped unexpectedly. Check the saved recording.")
            } finally {
                if (filled > 0) frames.offer(buffer.copyOf(filled))
                runCatching { record.stop() }
                runCatching { record.release() }
                frames.finish()
            }
        }

        private fun checkInput() {
            val config = runCatching { record.activeRecordingConfiguration }.getOrNull() ?: return
            if (config.isClientSilenced != silenced) {
                silenced = config.isClientSilenced
                warnings.add(
                    if (silenced) "Android silenced the microphone. This interval may be missing."
                    else "Microphone restored. Check the interrupted interval.",
                )
            }
            val device = runCatching { config.audioDevice?.id }.getOrNull() ?: return
            if (route != null && route != device) warnings.add("Audio input changed. Check the recording.")
            route = device
        }

        private fun writeRecording() {
            var forward = true
            var frameNumber = 0
            try {
                sink.use { file ->
                    frames.drain { samples ->
                        file.append(samples)
                        deliverWarnings()
                        if (++frameNumber % 5 == 0) runCatching { onLevel(Pcm16.level(samples)) }
                        // A model callback failure must never stop appending audio.
                        if (forward) {
                            try {
                                onAudio(samples)
                            } catch (_: Exception) {
                                forward = false
                                warn("Live transcription paused. Recording continues.")
                            }
                        }
                    }
                }
            } catch (_: PcmSink.LowStorage) {
                failure.set("Storage low. Recording stopped. Free space before recording again.")
            } catch (_: Exception) {
                failure.set("Cannot save more audio. Check the last saved part of this meeting.")
            } finally {
                stopping = true
                reader.join()
                deliverWarnings()
                failure.get()?.let { message -> runCatching { onEvent(message, true) } }
            }
        }

        private fun warn(message: String) {
            runCatching { onEvent(message, false) }
        }

        private fun deliverWarnings() {
            while (true) warn(warnings.poll() ?: return)
        }
    }
}
