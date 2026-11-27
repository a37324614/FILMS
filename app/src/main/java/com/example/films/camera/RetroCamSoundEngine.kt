package com.example.films.camera

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

object RetroCamSoundEngine {

    private const val SAMPLE_RATE = 44_100
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val shutterAndWindPcm: ShortArray by lazy { synthesizeShutterAndWind() }
    private val dialTickPcm: ShortArray by lazy { synthesizeDialTick() }

    /** 播放机械叶片快门 + 过片棘轮声（约 280ms） */
    fun playShutterAndWind() {
        playPcmAsync(shutterAndWindPcm)
    }

    /** 播放金属拨盘轻咔哒声（切换胶卷时） */
    fun playDialTick() {
        playPcmAsync(dialTickPcm)
    }

    private fun playPcmAsync(pcm: ShortArray) {
        scope.launch {
            var track: AudioTrack? = null
            try {
                val minBuf = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                val byteCount = pcm.size * 2
                val bufferSize = maxOf(minBuf, byteCount)

                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    Log.w("RetroCamSound", "AudioTrack 初始化失败")
                    return@launch
                }

                track.setVolume(AudioTrack.getMaxVolume())
                track.play()
                track.write(pcm, 0, pcm.size)

                // 补一小段静音尾巴，确保硬件缓冲区把最后一帧完整播完再释放
                val tail = ShortArray(2048)
                track.write(tail, 0, tail.size)

                val durationMs = ((pcm.size + tail.size) * 1000L) / SAMPLE_RATE
                delay(durationMs + 80L)
            } catch (e: Exception) {
                Log.e("RetroCamSound", "播放快门音效失败", e)
            } finally {
                runCatching {
                    track?.stop()
                    track?.release()
                }
            }
        }
    }

    private fun synthesizeShutterAndWind(): ShortArray {
        val totalSamples = (SAMPLE_RATE * 0.28f).toInt()
        val out = ShortArray(totalSamples)
        val rnd = Random(1998)

        for (i in 0 until totalSamples) {
            val t = i.toFloat() / SAMPLE_RATE
            var sample = 0.0

            // 1) 0~32ms：清脆金属前帘瞬态 + 机身共振
            if (t < 0.032f) {
                val env = exp(-t * 115.0)
                val noise = (rnd.nextDouble() * 2.0 - 1.0) * 0.80
                val metallic = sin(2.0 * PI * 1850.0 * t) * 0.50 +
                        sin(2.0 * PI * 3600.0 * t) * 0.30 +
                        sin(2.0 * PI * 520.0 * t) * 0.40
                sample += (noise + metallic) * env * 0.95
            }

            // 2) 45~95ms：后帘闭合低频厚重闷响
            if (t in 0.045f..0.095f) {
                val dt = t - 0.045f
                val env = exp(-dt * 85.0)
                val thud = sin(2.0 * PI * 210.0 * dt) * 0.70 +
                        sin(2.0 * PI * 680.0 * dt) * 0.30 +
                        (rnd.nextDouble() * 2.0 - 1.0) * 0.45
                sample += thud * env * 0.85
            }

            // 3) 125~265ms：4 声机械过片棘轮轻响
            val windStart = 0.125f
            if (t >= windStart && t < 0.265f) {
                val rel = t - windStart
                val stepPeriod = 0.034f
                val local = rel % stepPeriod
                if (local < 0.014f) {
                    val env = exp(-local * 260.0)
                    val tick = sin(2.0 * PI * 2600.0 * local) * 0.45 +
                            (rnd.nextDouble() * 2.0 - 1.0) * 0.55
                    sample += tick * env * 0.42
                }
            }

            out[i] = (sample.coerceIn(-0.98, 0.98) * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private fun synthesizeDialTick(): ShortArray {
        val totalSamples = (SAMPLE_RATE * 0.025f).toInt()
        val out = ShortArray(totalSamples)
        val rnd = Random(400)
        for (i in 0 until totalSamples) {
            val t = i.toFloat() / SAMPLE_RATE
            val env = exp(-t * 220.0)
            val s = (sin(2.0 * PI * 2200.0 * t) * 0.55 +
                    sin(2.0 * PI * 900.0 * t) * 0.35 +
                    (rnd.nextDouble() * 2.0 - 1.0) * 0.45) * env * 0.55
            out[i] = (s.coerceIn(-0.95, 0.95) * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }
}