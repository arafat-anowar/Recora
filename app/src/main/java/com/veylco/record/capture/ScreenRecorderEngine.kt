package com.veylco.record.capture

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.veylco.record.storage.RecoraStorageManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.min

class ScreenRecorderEngine(
    private val context: Context,
    private val mediaProjection: MediaProjection,
    private val audioMode: AudioMode,
    private val onStopCallback: () -> Unit
) {

    @Volatile
    private var isRecording = false

    @Volatile
    private var isPaused = false

    @Volatile
    private var isMicMuted = false

    private val isStopped = AtomicBoolean(false)
    private val muxerLock = Object()

    private var videoEncoder: MediaCodec? = null
    private var videoInputSurface: Surface? = null
    private var audioEncoder: MediaCodec? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaMuxer: MediaMuxer? = null

    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    @Volatile
    private var muxerStarted = false
    @Volatile
    private var hasWrittenSample = false

    private var outputPfd: ParcelFileDescriptor? = null
    private var pendingUri: Uri? = null

    private var audioRecordInternal: AudioRecord? = null
    private var audioRecordMic: AudioRecord? = null
    private var micChannelCount = 2

    private var videoBasePtsUs = -1L
    private var lastVideoPtsUs = -1L
    private var lastAudioPtsUs = -1L
    private var totalAudioFramesWritten = 0L

    @Volatile
    private var pauseStartNs = 0L
    @Volatile
    private var totalPausedUs = 0L

    private var videoDrainThread: Thread? = null
    private var audioCaptureThread: Thread? = null
    private var audioDrainThread: Thread? = null
    private var internalReaderThread: Thread? = null
    private var micReaderThread: Thread? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system")
            stopAsync()
        }
    }

    fun start() {
        try {
            val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val bounds = windowManager.maximumWindowMetrics.bounds
            val rawWidth = bounds.width()
            val rawHeight = bounds.height()
            val densityDpi = context.resources.displayMetrics.densityDpi

            val (pfd, uri) = RecoraStorageManager.createVideoFile(context)
            outputPfd = pfd
            pendingUri = uri

            mediaMuxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val (configuredWidth, configuredHeight) = setupVideoEncoder(rawWidth, rawHeight)
            val hasAudio = audioMode != AudioMode.NO_SOUND && setupAudioEncoder()

            val surface = videoEncoder!!.createInputSurface()
            videoInputSurface = surface
            videoEncoder!!.start()
            if (hasAudio) {
                audioEncoder?.start()
            }

            // CRITICAL (Android 14+ / API 34+): registerCallback MUST be called before createVirtualDisplay()
            mediaProjection.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))

            virtualDisplay = mediaProjection.createVirtualDisplay(
                "RecoraDisplay",
                configuredWidth,
                configuredHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                Handler(Looper.getMainLooper())
            )

            isRecording = true

            videoDrainThread = thread(name = "RecoraVideoDrain") { drainVideoEncoder() }
            if (hasAudio) {
                audioDrainThread = thread(name = "RecoraAudioDrain") { drainAudioEncoder() }
                audioCaptureThread = thread(name = "RecoraAudioCapture") { captureAndEncodeAudio() }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start ScreenRecorderEngine", e)
            cleanupResources(finalizeFile = false)
            throw e
        }
    }

    private fun setupVideoEncoder(rawWidth: Int, rawHeight: Int): Pair<Int, Int> {
        val mimeTypes = listOf(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaFormat.MIMETYPE_VIDEO_AVC)
        val fpsCandidates = listOf(60, 30)

        for (mime in mimeTypes) {
            val probeCodec = try {
                MediaCodec.createEncoderByType(mime)
            } catch (_: Exception) {
                continue
            }

            val caps = try {
                probeCodec.codecInfo.getCapabilitiesForType(mime).videoCapabilities
            } catch (_: Exception) {
                probeCodec.release()
                continue
            }

            val initialBitrate = getMaxBitrate(caps)
            val (targetWidth, targetHeight) = resolveSupportedSize(rawWidth, rawHeight, caps)
            probeCodec.release()

            for (fps in fpsCandidates) {
                var targetBitrate = initialBitrate
                for (attempt in 0 until 5) {
                    val codec = try {
                        MediaCodec.createEncoderByType(mime)
                    } catch (_: Exception) {
                        break
                    }

                    val format = MediaFormat.createVideoFormat(mime, targetWidth, targetHeight).apply {
                        setInteger(
                            MediaFormat.KEY_COLOR_FORMAT,
                            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                        )
                        setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                        if (fps >= 60) {
                            setInteger(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps)
                        }
                        setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 20_000L)
                    }

                    try {
                        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                        videoEncoder = codec
                        Log.i(TAG, "Video encoder configured: $mime ${targetWidth}x${targetHeight} @ ${fps}fps, ${targetBitrate}bps")
                        return Pair(targetWidth, targetHeight)
                    } catch (e: Exception) {
                        Log.w(TAG, "Encoder configure failed ($mime ${targetWidth}x${targetHeight} ${fps}fps ${targetBitrate}bps): ${e.message}")
                        try { codec.release() } catch (_: Exception) {}
                        targetBitrate = (targetBitrate * 0.8).toInt().coerceAtLeast(2_000_000)
                    }
                }
            }
        }

        throw IllegalStateException("Failed to configure hardware video encoder")
    }

    private fun resolveSupportedSize(
        rawWidth: Int,
        rawHeight: Int,
        caps: MediaCodecInfo.VideoCapabilities
    ): Pair<Int, Int> {
        val wAlign = caps.widthAlignment.coerceAtLeast(2)
        val hAlign = caps.heightAlignment.coerceAtLeast(2)

        fun alignDown(value: Int, align: Int): Int {
            val step = if (align % 2 == 0) align else align * 2
            return ((value / step) * step).coerceAtLeast(step)
        }

        var w = alignDown(rawWidth, wAlign)
        var h = alignDown(rawHeight, hAlign)

        if (caps.isSizeSupported(w, h)) return Pair(w, h)

        // Try progressively smaller aspect-preserving sizes if native resolution isn't accepted
        val scaleFactors = listOf(0.9f, 0.8f, 0.75f, 0.66f, 0.5f)
        for (scale in scaleFactors) {
            val sw = alignDown((rawWidth * scale).toInt(), wAlign)
            val sh = alignDown((rawHeight * scale).toInt(), hAlign)
            if (caps.isSizeSupported(sw, sh)) return Pair(sw, sh)
        }

        return Pair(alignDown(min(w, 1080), wAlign), alignDown(min(h, 1920), hAlign))
    }

    private fun getMaxBitrate(caps: MediaCodecInfo.VideoCapabilities): Int {
        return try {
            caps.bitrateRange.upper.coerceIn(4_000_000, 25_000_000)
        } catch (_: Exception) {
            12_000_000
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupAudioEncoder(): Boolean {
        val hasMicPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        // Create internal AudioPlaybackCapture recorder
        if (audioMode == AudioMode.MEDIA_SOUNDS || audioMode == AudioMode.MEDIA_AND_MIC) {
            try {
                val minBufInternal = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(CHUNK_SHORTS * 2)

                val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()

                val rec = AudioRecord.Builder()
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                            .build()
                    )
                    .setAudioPlaybackCaptureConfig(config)
                    .setBufferSizeInBytes(minBufInternal * 2)
                    .build()

                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    audioRecordInternal = rec
                } else {
                    rec.release()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Internal audio capture init failed: ${e.message}")
            }
        }

        // Create microphone recorder (try stereo first, fall back to mono if device doesn't support stereo mic)
        if (audioMode == AudioMode.MEDIA_AND_MIC && hasMicPermission) {
            audioRecordMic = createMicAudioRecord(AudioFormat.CHANNEL_IN_STEREO, 2)
                ?: createMicAudioRecord(AudioFormat.CHANNEL_IN_MONO, 1)
        }

        if (audioRecordInternal == null && audioRecordMic == null) {
            Log.w(TAG, "No audio sources available; continuing video-only")
            return false
        }

        return try {
            val audioFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                SAMPLE_RATE,
                OUTPUT_CHANNELS
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }

            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            audioEncoder = codec
            true
        } catch (e: Exception) {
            Log.w(TAG, "Audio encoder configure failed: ${e.message}; continuing video-only")
            audioRecordInternal?.release()
            audioRecordInternal = null
            audioRecordMic?.release()
            audioRecordMic = null
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun createMicAudioRecord(channelMask: Int, channels: Int): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null

        return try {
            val rec = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 2, CHUNK_SHORTS * 2)
            )
            if (rec.state == AudioRecord.STATE_INITIALIZED) {
                micChannelCount = channels
                rec
            } else {
                rec.release()
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Mic init failed for channels=$channels: ${e.message}")
            null
        }
    }

    private fun captureAndEncodeAudio() {
        val internal = audioRecordInternal
        val mic = audioRecordMic
        val codec = audioEncoder ?: return

        try {
            internal?.startRecording()
        } catch (e: Exception) {
            Log.w(TAG, "internal startRecording failed: ${e.message}")
        }
        try {
            mic?.startRecording()
        } catch (e: Exception) {
            Log.w(TAG, "mic startRecording failed: ${e.message}")
        }

        if (internal != null && mic != null) {
            captureMixedAudio(internal, mic, codec)
        } else if (internal != null) {
            captureSingleAudio(internal, codec, isStereo = true, respectMute = false)
        } else if (mic != null) {
            captureSingleAudio(mic, codec, isStereo = micChannelCount == 2, respectMute = true)
        }

        queueAudioEndOfStream(codec)
    }

    private fun captureSingleAudio(
        record: AudioRecord,
        codec: MediaCodec,
        isStereo: Boolean,
        respectMute: Boolean
    ) {
        val readShorts = if (isStereo) CHUNK_SHORTS else CHUNK_SHORTS / 2
        val pcmBuf = ShortArray(readShorts)
        val outBytes = ByteArray(CHUNK_SHORTS * 2)

        while (isRecording) {
            val read = record.read(pcmBuf, 0, pcmBuf.size, AudioRecord.READ_BLOCKING)
            if (read <= 0) {
                if (!isRecording) break
                try { Thread.sleep(5) } catch (_: InterruptedException) { break }
                continue
            }

            if (isPaused || !muxerStarted) {
                continue
            }

            val stereoShorts = if (isStereo) read else read * 2
            val muted = respectMute && isMicMuted
            for (i in 0 until read) {
                val sample = if (muted) 0 else pcmBuf[i].toInt()
                val lo = (sample and 0xFF).toByte()
                val hi = ((sample shr 8) and 0xFF).toByte()
                if (isStereo) {
                    val idx = i * 2
                    outBytes[idx] = lo
                    outBytes[idx + 1] = hi
                } else {
                    val idx = i * 4
                    outBytes[idx] = lo
                    outBytes[idx + 1] = hi
                    outBytes[idx + 2] = lo
                    outBytes[idx + 3] = hi
                }
            }

            queueAudioPcm(codec, outBytes, stereoShorts * 2, stereoShorts / OUTPUT_CHANNELS)
        }
    }

    private fun captureMixedAudio(
        internal: AudioRecord,
        mic: AudioRecord,
        codec: MediaCodec
    ) {
        val internalRing = PcmRingBuffer(SAMPLE_RATE) // ~0.5s stereo
        val micRing = PcmRingBuffer(SAMPLE_RATE)

        internalReaderThread = thread(name = "RecoraInternalAudioRead") {
            val buf = ShortArray(CHUNK_SHORTS)
            while (isRecording) {
                val read = internal.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                if (read > 0) {
                    internalRing.write(buf, read)
                } else if (isRecording) {
                    try { Thread.sleep(5) } catch (_: InterruptedException) { break }
                }
            }
        }

        micReaderThread = thread(name = "RecoraMicAudioRead") {
            val readSize = if (micChannelCount == 2) CHUNK_SHORTS else CHUNK_SHORTS / 2
            val raw = ShortArray(readSize)
            val stereo = ShortArray(CHUNK_SHORTS)
            while (isRecording) {
                val read = mic.read(raw, 0, raw.size, AudioRecord.READ_BLOCKING)
                if (read > 0) {
                    if (micChannelCount == 2) {
                        micRing.write(raw, read)
                    } else {
                        for (i in 0 until read) {
                            val s = raw[i]
                            stereo[i * 2] = s
                            stereo[i * 2 + 1] = s
                        }
                        micRing.write(stereo, read * 2)
                    }
                } else if (isRecording) {
                    try { Thread.sleep(5) } catch (_: InterruptedException) { break }
                }
            }
        }

        val internalChunk = ShortArray(CHUNK_SHORTS)
        val micChunk = ShortArray(CHUNK_SHORTS)
        val outBytes = ByteArray(CHUNK_SHORTS * 2)
        val chunkDurationNs = (CHUNK_FRAMES * 1_000_000_000L) / SAMPLE_RATE
        var nextMixNs = System.nanoTime()

        while (isRecording) {
            val now = System.nanoTime()
            if (now < nextMixNs) {
                val sleepMs = ((nextMixNs - now) / 1_000_000L).coerceAtLeast(1L)
                try { Thread.sleep(sleepMs) } catch (_: InterruptedException) { break }
            }
            nextMixNs += chunkDurationNs
            if (System.nanoTime() - nextMixNs > chunkDurationNs * 4) {
                nextMixNs = System.nanoTime()
            }

            val rInternal = internalRing.read(internalChunk, CHUNK_SHORTS)
            val rMic = micRing.read(micChunk, CHUNK_SHORTS)

            if (isPaused || !muxerStarted) continue

            val muted = isMicMuted
            for (i in 0 until CHUNK_SHORTS) {
                val s1 = if (i < rInternal) internalChunk[i].toInt() else 0
                val s2 = if (!muted && i < rMic) micChunk[i].toInt() else 0
                var mixed = s1 + s2
                if (mixed > 32767) mixed = 32767
                if (mixed < -32768) mixed = -32768
                val idx = i * 2
                outBytes[idx] = (mixed and 0xFF).toByte()
                outBytes[idx + 1] = ((mixed shr 8) and 0xFF).toByte()
            }

            queueAudioPcm(codec, outBytes, CHUNK_SHORTS * 2, CHUNK_FRAMES)
        }
    }

    private fun queueAudioPcm(codec: MediaCodec, data: ByteArray, lengthBytes: Int, frameCount: Int) {
        if (lengthBytes <= 0 || !isRecording) return
        try {
            val inputIndex = codec.dequeueInputBuffer(10_000)
            if (inputIndex >= 0) {
                val inputBuffer = codec.getInputBuffer(inputIndex) ?: return
                inputBuffer.clear()
                inputBuffer.put(data, 0, lengthBytes)
                val ptsUs = (totalAudioFramesWritten * 1_000_000L) / SAMPLE_RATE
                totalAudioFramesWritten += frameCount
                codec.queueInputBuffer(inputIndex, 0, lengthBytes, ptsUs, 0)
            }
        } catch (e: Exception) {
            if (isRecording) {
                Log.w(TAG, "queueAudioPcm failed: ${e.message}")
            }
        }
    }

    private fun queueAudioEndOfStream(codec: MediaCodec) {
        try {
            val inputIndex = codec.dequeueInputBuffer(20_000)
            if (inputIndex >= 0) {
                val ptsUs = (totalAudioFramesWritten * 1_000_000L) / SAMPLE_RATE
                codec.queueInputBuffer(inputIndex, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        } catch (_: Exception) {}
    }

    private fun drainVideoEncoder() {
        val codec = videoEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        var eosAfterStopCount = 0

        while (true) {
            val outputIndex = try {
                codec.dequeueOutputBuffer(bufferInfo, 10_000)
            } catch (e: Exception) {
                Log.w(TAG, "video dequeueOutputBuffer failed: ${e.message}")
                break
            }

            if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!isRecording) {
                    eosAfterStopCount++
                    if (eosAfterStopCount > 100) break // ~1s safety exit
                }
                continue
            }

            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(muxerLock) {
                    if (videoTrackIndex < 0) {
                        videoTrackIndex = mediaMuxer!!.addTrack(codec.outputFormat)
                        checkStartMuxerLocked()
                    }
                }
            } else if (outputIndex >= 0) {
                val encodedData = codec.getOutputBuffer(outputIndex)
                val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0

                if (encodedData != null && muxerStarted && !isConfig && bufferInfo.size > 0 && !isPaused) {
                    val rawPtsUs = bufferInfo.presentationTimeUs
                    if (videoBasePtsUs < 0L) {
                        videoBasePtsUs = rawPtsUs
                    }
                    val adjustedPtsUs = (rawPtsUs - videoBasePtsUs) - totalPausedUs
                    if (adjustedPtsUs > lastVideoPtsUs) {
                        lastVideoPtsUs = adjustedPtsUs
                        bufferInfo.presentationTimeUs = adjustedPtsUs
                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)
                        synchronized(muxerLock) {
                            if (muxerStarted) {
                                try {
                                    mediaMuxer?.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                                    hasWrittenSample = true
                                } catch (e: Exception) {
                                    Log.w(TAG, "writeSampleData(video) failed: ${e.message}")
                                }
                            }
                        }
                    }
                }

                try { codec.releaseOutputBuffer(outputIndex, false) } catch (_: Exception) {}
                if (isEos) break
            }
        }
    }

    private fun drainAudioEncoder() {
        val codec = audioEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        var eosAfterStopCount = 0

        while (true) {
            val outputIndex = try {
                codec.dequeueOutputBuffer(bufferInfo, 10_000)
            } catch (e: Exception) {
                Log.w(TAG, "audio dequeueOutputBuffer failed: ${e.message}")
                break
            }

            if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!isRecording) {
                    eosAfterStopCount++
                    if (eosAfterStopCount > 100) break
                }
                continue
            }

            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(muxerLock) {
                    if (audioTrackIndex < 0) {
                        audioTrackIndex = mediaMuxer!!.addTrack(codec.outputFormat)
                        checkStartMuxerLocked()
                    }
                }
            } else if (outputIndex >= 0) {
                val encodedData = codec.getOutputBuffer(outputIndex)
                val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0

                if (encodedData != null && muxerStarted && !isConfig && bufferInfo.size > 0 && !isPaused) {
                    val ptsUs = bufferInfo.presentationTimeUs
                    if (ptsUs > lastAudioPtsUs) {
                        lastAudioPtsUs = ptsUs
                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)
                        synchronized(muxerLock) {
                            if (muxerStarted) {
                                try {
                                    mediaMuxer?.writeSampleData(audioTrackIndex, encodedData, bufferInfo)
                                    hasWrittenSample = true
                                } catch (e: Exception) {
                                    Log.w(TAG, "writeSampleData(audio) failed: ${e.message}")
                                }
                            }
                        }
                    }
                }

                try { codec.releaseOutputBuffer(outputIndex, false) } catch (_: Exception) {}
                if (isEos) break
            }
        }
    }

    private fun checkStartMuxerLocked() {
        val needsAudio = audioEncoder != null
        if (!muxerStarted && videoTrackIndex >= 0 && (!needsAudio || audioTrackIndex >= 0)) {
            mediaMuxer!!.start()
            muxerStarted = true
            Log.i(TAG, "MediaMuxer started (videoTrack=$videoTrackIndex, audioTrack=$audioTrackIndex)")
        }
    }

    fun pause() {
        if (isRecording && !isPaused) {
            pauseStartNs = System.nanoTime()
            isPaused = true
        }
    }

    fun resume() {
        if (isRecording && isPaused) {
            totalPausedUs += (System.nanoTime() - pauseStartNs) / 1000L
            isPaused = false
        }
    }

    fun setMicMuted(muted: Boolean) {
        isMicMuted = muted
    }

    private fun stopAsync() {
        thread(name = "RecoraStopAsync") { stop() }
    }

    fun stop() {
        if (!isStopped.compareAndSet(false, true)) return

        if (isPaused) {
            totalPausedUs += (System.nanoTime() - pauseStartNs) / 1000L
            isPaused = false
        }

        isRecording = false

        // 1. Stop audio capture records so blocking reads unblock immediately
        try { audioRecordInternal?.stop() } catch (_: Exception) {}
        try { audioRecordMic?.stop() } catch (_: Exception) {}

        // 2. Signal EOS to video encoder before draining
        try { videoEncoder?.signalEndOfInputStream() } catch (_: Exception) {}

        // 3. Join threads cleanly so muxer receives final samples
        try { internalReaderThread?.join(1000) } catch (_: Exception) {}
        try { micReaderThread?.join(1000) } catch (_: Exception) {}
        try { audioCaptureThread?.join(1500) } catch (_: Exception) {}
        try { videoDrainThread?.join(2500) } catch (_: Exception) {}
        try { audioDrainThread?.join(2000) } catch (_: Exception) {}

        cleanupResources(finalizeFile = muxerStarted && hasWrittenSample)
        onStopCallback()
    }

    private fun cleanupResources(finalizeFile: Boolean) {
        try { mediaProjection.unregisterCallback(projectionCallback) } catch (_: Exception) {}

        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null

        try { audioRecordInternal?.release() } catch (_: Exception) {}
        audioRecordInternal = null

        try { audioRecordMic?.release() } catch (_: Exception) {}
        audioRecordMic = null

        try { videoEncoder?.stop() } catch (_: Exception) {}
        try { videoEncoder?.release() } catch (_: Exception) {}
        videoEncoder = null

        try { videoInputSurface?.release() } catch (_: Exception) {}
        videoInputSurface = null

        try { audioEncoder?.stop() } catch (_: Exception) {}
        try { audioEncoder?.release() } catch (_: Exception) {}
        audioEncoder = null

        synchronized(muxerLock) {
            if (muxerStarted) {
                try { mediaMuxer?.stop() } catch (e: Exception) {
                    Log.w(TAG, "mediaMuxer.stop() failed: ${e.message}")
                }
            }
            muxerStarted = false
            try { mediaMuxer?.release() } catch (_: Exception) {}
            mediaMuxer = null
        }

        try { outputPfd?.close() } catch (_: Exception) {}
        outputPfd = null

        pendingUri?.let { uri ->
            if (finalizeFile) {
                RecoraStorageManager.finalizeVideoFile(context, uri)
            } else {
                RecoraStorageManager.deletePendingFile(context, uri)
            }
        }
        pendingUri = null
    }

    private class PcmRingBuffer(capacity: Int) {
        private val buffer = ShortArray(capacity)
        private var readPos = 0
        private var writePos = 0
        private var size = 0

        @Synchronized
        fun write(src: ShortArray, count: Int) {
            for (i in 0 until count) {
                if (size == buffer.size) {
                    readPos = (readPos + 1) % buffer.size
                    size--
                }
                buffer[writePos] = src[i]
                writePos = (writePos + 1) % buffer.size
                size++
            }
        }

        @Synchronized
        fun read(dst: ShortArray, maxCount: Int): Int {
            val toRead = min(maxCount, size)
            for (i in 0 until toRead) {
                dst[i] = buffer[readPos]
                readPos = (readPos + 1) % buffer.size
            }
            size -= toRead
            return toRead
        }
    }

    companion object {
        private const val TAG = "ScreenRecorderEngine"
        private const val SAMPLE_RATE = 48_000
        private const val OUTPUT_CHANNELS = 2
        private const val AUDIO_BITRATE = 320_000
        private const val CHUNK_FRAMES = 1024
        private const val CHUNK_SHORTS = CHUNK_FRAMES * OUTPUT_CHANNELS
    }
}
