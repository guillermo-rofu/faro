package cl.faro.ocr

import android.content.Context
import android.net.Uri
import cl.faro.vehicle.OcrLine
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Lectura del padrón con Google ML Kit: corre 100 % en el teléfono, gratis y sin internet.
 * La foto nunca sale del dispositivo; solo se usan marca, modelo, año y VIN.
 */
object PadronOcr {

    suspend fun read(context: Context, uri: Uri): List<OcrLine> {
        val image = InputImage.fromFilePath(context, uri)   // respeta la rotación EXIF de la foto
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val text = suspendCancellableCoroutine { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { cont.resume(it) }
                    .addOnFailureListener { cont.resumeWithException(it) }
            }
            return text.textBlocks.flatMap { block ->
                block.lines.mapNotNull { line ->
                    val b = line.boundingBox ?: return@mapNotNull null
                    OcrLine(line.text, b.left, b.top, b.right, b.bottom)
                }
            }
        } finally {
            recognizer.close()
        }
    }
}
