package app.rogertts.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import app.rogertts.speech.Lead
import app.rogertts.speech.NativeTts
import app.rogertts.speech.SpeechEngine
import app.rogertts.speech.cleanForTts
import app.rogertts.speech.seedOf
import app.rogertts.speech.speechPieces
import app.rogertts.voice.TtsVoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.random.Random
import javax.inject.Inject
import javax.inject.Singleton

/** Plays one sample sentence in a voice on the phone's speaker: the settings page's 试听. */
@Singleton
class PreviewPlayer @Inject constructor(
    private val engine: SpeechEngine,
    private val prefs: Prefs,
) {

    /** Runs on a background thread; returns the failure, if any. */
    suspend fun speak(text: String, voice: TtsVoice): Throwable? = withContext(Dispatchers.IO) {
        // The model speaks one passage at a time, so this sample cannot run while a system
        // reading is using it: take the engine for the whole audition, and give it back
        // afterwards — that also arms the idle release, which a preview never used to do.
        val token = Any()
        if (!engine.beginPreview(token)) {
            return@withContext IllegalStateException("the engine is speaking")
        }
        try {
            val track = openTrack()
            try {
                // stop()/release() right after the last write would cut off the frames still in
                // the track's buffer: wait until the playback head has reached what we wrote.
                var writtenFrames = 0
                track.play()
                fun emit(pcm: ShortArray, n: Int) {
                    val bytes = ByteArray(n * 2)
                    for (i in 0 until n) {
                        bytes[2 * i] = (pcm[i].toInt() and 0xFF).toByte()
                        bytes[2 * i + 1] = ((pcm[i].toInt() shr 8) and 0xFF).toByte()
                    }
                    track.write(bytes, 0, n * 2, AudioTrack.WRITE_BLOCKING)
                    writtenFrames += n
                }
                val clean = cleanForTts(text, stripEmoji = prefs.stripEmoji, dropBrackets = prefs.dropBrackets)
                // The voice's tune-page overrides take effect on the very next audition: read
                // them once per sample so speed, splitting and every piece see the same values.
                val tune = prefs.tunes.get(voice.id)
                    .resolve(voice, prefs.speedPercent, prefs.pitchPercent, prefs.maxSentenceLength)
                val speed = Speed(tune.speedPercent / 100f, tune.pitchPercent / 100f, NativeTts.SAMPLE_RATE)
                val pieces = speechPieces(clean, tune.maxSentenceLength)
                for ((index, piece) in pieces.withIndex()) {
                    val seed = (if (prefs.randomSeed) Random.nextLong() else seedOf(voice.id, voice.language, piece)) + tune.seedOffset
                    val lead = if (index == 0) Lead.SENTENCE else Lead.NONE
                    val ok = engine.synthesize(piece, voice, voice.language, seed, lead, tune) { pcm, n ->
                        speed.feed(pcm, n, ::emit)
                        true
                    }
                    // Cancelled (a reading wanted the engine back): the rest of the sample
                    // would only be spoken over that reading.
                    if (!ok) break
                }
                speed.flush(::emit)
                val deadline = SystemClock.uptimeMillis() + 10_000
                while (track.playbackHeadPosition < writtenFrames && SystemClock.uptimeMillis() < deadline) {
                    Thread.sleep(10)
                }
                null
            } finally {
                runCatching { track.stop() }
                track.release()
            }
        } catch (e: Throwable) {
            e
        } finally {
            runCatching { engine.flushStats() }
            engine.endUtterance()
        }
    }

    private fun openTrack(): AudioTrack {
        val sampleRate = NativeTts.SAMPLE_RATE
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuf, 64 * 1024))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }
}
