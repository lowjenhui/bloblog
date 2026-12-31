package app.bloblog

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.channels.FileChannel

/** [piece] is one piece of sound, -1..1. */
fun interface Recogniser { fun scores(piece: FloatArray): Scores }

private const val SPEECH = 0 // positions among YAMNet's 521 sounds
private const val SNORING = 38
private const val SOUNDS = 521

/** Google's YAMNet, bundled in the app and run by LiteRT on one CPU thread. */
class YamnetRecogniser(context: Context) : Recogniser, Closeable {
    private val interpreter = context.assets.openFd("yamnet.tflite").use { asset ->
        // mapped, not read into memory; the mapping outlives the file handle
        val model = FileInputStream(asset.fileDescriptor).use {
            it.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.declaredLength)
        }
        Interpreter(model, Interpreter.Options().setNumThreads(1))
    }
    private val out = arrayOf(FloatArray(SOUNDS))

    override fun scores(piece: FloatArray): Scores {
        interpreter.run(piece, out)
        return Scores(snore = out[0][SNORING], speech = out[0][SPEECH])
    }

    override fun close() = interpreter.close()
}
