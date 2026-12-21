package com.arafat.recora.capture

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.*
import android.media.projection.MediaProjection
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import com.arafat.recora.storage.RecoraStorageManager
import java.io.FileDescriptor
import java.nio.ByteBuffer
import kotlin.concurrent.thread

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

    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaMuxer: MediaMuxer? = null

    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var muxerStarted = false

    private var outputFileDescriptor: FileDescriptor? = null
    private var pendingUri: android.net.Uri? = null

    private var audioRecordInternal: AudioRecord? = null
    private var audioRecordMic: AudioRecord? = null
    @Volatile
    private var isMicMuted = false

    private var startTimeNs: Long = 0
    private var totalPausedDurationUs: Long = 0
    private var pauseStartUs: Long = 0

    fun start() {
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)

        var width = metrics.widthPixels
        var height = metrics.heightPixels
        val densityDpi = metrics.densityDpi

        // Align dimensions to even values (multiples of 16 required by hardware encoders)
        width = (width / 16) * 16
        height = (height / 16) * 16

        // Prepare output file in MediaStore DCIM/Screen recordings
        val (fd, uri) = RecoraStorageManager.createVideoFile(context)
        outputFileDescriptor = fd
        pendingUri = uri

        mediaMuxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        setupVideoEncoder(width, height)
        if (audioMode != AudioMode.NO_SOUND) {
            setupAudioEncoder()
        }

        val surface = videoEncoder!!.createInputSurface()
        videoEncoder!!.start()
        audioEncoder?.start()

        virtualDisplay = mediaProjection.createVirtualDisplay(
            "RecoraDisplay",
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            surface,
            null,
            null
        )

        isRecording = true
        startTimeNs = System.nanoTime()

        thread(name = "RecoraVideoDrainThread") { drainVideoEncoder() }
        if (audioMode != AudioMode.NO_SOUND) {
            thread(name = "RecoraAudioCaptureThread") { captureAndEncodeAudio() }
            thread(name = "RecoraAudioDrainThread") { drainAudioEncoder() }
        }

        mediaProjection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stop()
            }
        }, null)
    }

    private fun setupVideoEncoder(width: Int, height: Int) {
        val mimeTypes = listOf(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaFormat.MIMETYPE_VIDEO_AVC)
        var encoderConfigured = false

        for (mime in mimeTypes) {
            val codec = try {
                MediaCodec.createEncoderByType(mime)
            } catch (e: Exception) {
                continue
            }

            var targetBitrate = getMaxBitrate(codec, mime)
            var attempts = 0

            while (attempts < 5 && !encoderConfigured) {
                val format = MediaFormat.createVideoFormat(mime, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger("max-fps-to-encoder", 60)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        setInteger(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 20_000) // 50 fps repeat
                    }
                }

                try {
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    videoEncoder = codec
                    encoderConfigured = true
                } catch (e: Exception) {
                    attempts++
                    targetBitrate = (targetBitrate * 0.8).toInt()
                }
            }

            if (encoderConfigured) break else codec.release()
        }

        if (!encoderConfigured || videoEncoder == null) {
            throw IllegalStateException("Failed to configure hardware video encoder")
        }
    }

    private fun getMaxBitrate(codec: MediaCodec, mime: String): Int {
        return try {
            val caps = codec.codecInfo.getCapabilitiesForType(mime)
            val range = caps.videoCapabilities.bitrateRange
            range.upper.coerceIn(4_000_000, 25_000_000)
        } catch (_: Exception) {
            12_000_000 // Safe default 12 Mbps
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun setupAudioEncoder() {
        val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48000, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 320_000) // 320 kbps
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audioEncoder = codec

        val minBufSize = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && (audioMode == AudioMode.MEDIA_SOUNDS || audioMode == AudioMode.MEDIA_AND_MIC)) {
            val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            audioRecordInternal = AudioRecord.Builder()
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(48000)
                        .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                        .build()
                )
                .setAudioPlaybackCaptureConfig(config)
                .setBufferSizeInBytes(minBufSize * 2)
                .build()
        }

        if (audioMode == AudioMode.MEDIA_AND_MIC) {
            try {
                audioRecordMic = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    48000,
                    AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBufSize * 2
                )
            } catch (_: Exception) {}
        }
    }

    private fun captureAndEncodeAudio() {
        audioRecordInternal?.startRecording()
        audioRecordMic?.startRecording()

        val bufferSize = 4096
        val internalBuf = ShortArray(bufferSize / 2)
        val micBuf = ShortArray(bufferSize / 2)
        val mixedBuf = ByteArray(bufferSize)

        while (isRecording) {
            if (isPaused) {
                Thread.sleep(20)
                continue
            }

            val readInternal = audioRecordInternal?.read(internalBuf, 0, internalBuf.size) ?: 0
            val readMic = if (!isMicMuted) (audioRecordMic?.read(micBuf, 0, micBuf.size) ?: 0) else 0

            val samplesToMix = maxOf(readInternal, readMic)
            if (samplesToMix > 0) {
                for (i in 0 until samplesToMix) {
                    val s1 = if (i < readInternal) internalBuf[i].toInt() else 0
                    val s2 = if (i < readMic) micBuf[i].toInt() else 0
                    var mixed = s1 + s2
                    if (mixed > 32767) mixed = 32767
                    if (mixed < -32768) mixed = -32768

                    val index = i * 2
                    mixedBuf[index] = (mixed and 0xFF).toByte()
                    mixedBuf[index + 1] = ((mixed shr 8) and 0xFF).toByte()
                }

                val codec = audioEncoder ?: break
                val inputBufferIndex = codec.dequeueInputBuffer(10_000)
                if (inputBufferIndex >= 0) {
                    val inputBuffer = codec.getInputBuffer(inputBufferIndex) ?: continue
                    inputBuffer.clear()
                    inputBuffer.put(mixedBuf, 0, samplesToMix * 2)
                    val ptsUs = (System.nanoTime() - startTimeNs) / 1000 - totalPausedDurationUs
                    codec.queueInputBuffer(inputBufferIndex, 0, samplesToMix * 2, ptsUs, 0)
                }
            }
        }
    }

    private fun drainVideoEncoder() {
        val codec = videoEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()

        while (isRecording || muxerStarted) {
            val outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
            if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(this) {
                    videoTrackIndex = mediaMuxer!!.addTrack(codec.outputFormat)
                    checkStartMuxer()
                }
            } else if (outputBufferIndex >= 0) {
                val encodedData = codec.getOutputBuffer(outputBufferIndex)
                if (encodedData != null && muxerStarted && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    if (bufferInfo.size != 0 && !isPaused) {
                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)
                        bufferInfo.presentationTimeUs = bufferInfo.presentationTimeUs - totalPausedDurationUs
                        synchronized(this) {
                            mediaMuxer?.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                        }
                    }
                }
                codec.releaseOutputBuffer(outputBufferIndex, false)
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
            }
        }
    }

    private fun drainAudioEncoder() {
        val codec = audioEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()

        while (isRecording || muxerStarted) {
            val outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
            if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(this) {
                    audioTrackIndex = mediaMuxer!!.addTrack(codec.outputFormat)
                    checkStartMuxer()
                }
            } else if (outputBufferIndex >= 0) {
                val encodedData = codec.getOutputBuffer(outputBufferIndex)
                if (encodedData != null && muxerStarted && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    if (bufferInfo.size != 0 && !isPaused) {
                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)
                        synchronized(this) {
                            mediaMuxer?.writeSampleData(audioTrackIndex, encodedData, bufferInfo)
                        }
                    }
                }
                codec.releaseOutputBuffer(outputBufferIndex, false)
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
            }
        }
    }

    @Synchronized
    private fun checkStartMuxer() {
        val needsAudio = audioMode != AudioMode.NO_SOUND
        if (!muxerStarted && videoTrackIndex >= 0 && (!needsAudio || audioTrackIndex >= 0)) {
            mediaMuxer!!.start()
            muxerStarted = true
        }
    }

    fun pause() {
        if (isRecording && !isPaused) {
            isPaused = true
            pauseStartUs = (System.nanoTime() - startTimeNs) / 1000
        }
    }

    fun resume() {
        if (isRecording && isPaused) {
            val nowUs = (System.nanoTime() - startTimeNs) / 1000
            totalPausedDurationUs += (nowUs - pauseStartUs)
            isPaused = false
        }
    }

    fun setMicMuted(muted: Boolean) {
        isMicMuted = muted
    }

    fun stop() {
        if (!isRecording) return
        isRecording = false

        try {
            audioRecordInternal?.stop()
            audioRecordInternal?.release()
            audioRecordMic?.stop()
            audioRecordMic?.release()
        } catch (_: Exception) {}

        try {
            virtualDisplay?.release()
            videoEncoder?.stop()
            videoEncoder?.release()
            audioEncoder?.stop()
            audioEncoder?.release()
        } catch (_: Exception) {}

        try {
            if (muxerStarted) {
                mediaMuxer?.stop()
                mediaMuxer?.release()
            }
        } catch (_: Exception) {}

        pendingUri?.let { uri ->
            RecoraStorageManager.finalizeVideoFile(context, uri)
        }

        onStopCallback()
    }
}
