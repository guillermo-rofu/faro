package cl.faro.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.PadronState
import cl.faro.ocr.PadronOcr
import cl.faro.ui.components.Pill
import cl.faro.ui.components.SectionCard
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.Outline
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn
import cl.faro.vehicle.BodyStyle
import cl.faro.vehicle.VinCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Archivo temporal en la caché para la foto (se borra después de leerla). */
private fun newPhotoUri(context: Context): Uri {
    val dir = File(context.cacheDir, "padron").apply { mkdirs() }
    val file = File(dir, "padron.jpg")
    return FileProvider.getUriForFile(context, "${context.packageName}.files", file)
}

@Composable
fun PadronCard(ps: PadronState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var photoUri by remember { mutableStateOf<Uri?>(null) }

    fun read(uri: Uri, deleteAfter: Boolean) {
        MonitorManager.padronReading(true)
        scope.launch {
            try {
                val lines = PadronOcr.read(context, uri)
                MonitorManager.padronReading(false)
                MonitorManager.onPadronRead(lines)
            } catch (e: Exception) {
                MonitorManager.padronReading(false, "No se pudo leer la foto (${e.message ?: "error"}). Intenta de nuevo.")
            } finally {
                if (deleteAfter) withContext(Dispatchers.IO) { runCatching { File(context.cacheDir, "padron/padron.jpg").delete() } }
            }
        }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = photoUri
        if (ok && uri != null) read(uri, deleteAfter = true)
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) read(uri, deleteAfter = false)
    }

    SectionCard(title = "Identificar con el padrón") {
        Text(
            "Saca una foto al padrón (certificado de inscripción). Faro lo lee en tu teléfono —la foto no sale de él— y busca tu versión exacta en el catálogo oficial de homologación.",
            style = MaterialTheme.typography.bodySmall, color = TextMuted,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { newPhotoUri(context).also { photoUri = it; camera.launch(it) } },
                enabled = !ps.reading && !ps.searching,
                modifier = Modifier.weight(1f),
            ) { Text("Sacar foto") }
            OutlinedButton(
                onClick = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                enabled = !ps.reading && !ps.searching,
                modifier = Modifier.weight(1f),
            ) { Text("Desde galería") }
        }
        if (ps.reading || ps.searching) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp), color = Accent)
            Text(if (ps.reading) "Leyendo el padrón…" else "Buscando en el catálogo…", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
        ps.data?.let { d -> PadronFields(ps, d.make.orEmpty(), d.model.orEmpty(), d.year) }
        VinCheckRow(ps.vinCheck)
        if (ps.candidates.isNotEmpty() && !ps.done) Candidates(ps)
        if (ps.message.isNotBlank()) {
            val color = when {
                ps.vinCheck == VinCheck.MISMATCH -> Crit
                ps.done -> Ok
                else -> Warn
            }
            Text(ps.message, style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.padding(top = 8.dp))
        }
        if (ps.done) TextButton(onClick = { MonitorManager.resetPadron() }) { Text("Leer otro padrón") }
    }
}

@Composable
private fun PadronFields(ps: PadronState, make0: String, model0: String, year0: Int?) {
    var make by rememberSaveable(make0) { mutableStateOf(make0) }
    var model by rememberSaveable(model0) { mutableStateOf(model0) }
    var year by rememberSaveable(year0) { mutableStateOf(year0?.toString().orEmpty()) }
    val changed = make != make0 || model != model0 || year != year0?.toString().orEmpty()
    Spacer(Modifier.height(10.dp))
    Text("Lo que leí (corrige si hace falta)", style = MaterialTheme.typography.labelLarge)
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(make, { make = it }, label = { Text("Marca") }, singleLine = true, modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
        OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4) }, label = { Text("Año") }, singleLine = true,
            modifier = Modifier.width(96.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    }
    OutlinedTextField(model, { model = it }, label = { Text("Modelo (como dice el padrón)") }, singleLine = true,
        modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
    if (changed) TextButton(onClick = { MonitorManager.editPadron(make, model, year.toIntOrNull()) }, enabled = !ps.searching) {
        Text("Buscar de nuevo")
    }
}

@Composable
private fun VinCheckRow(check: VinCheck) {
    val (text, color) = when (check) {
        VinCheck.MATCH -> "El VIN del padrón coincide con el del auto" to Ok
        VinCheck.OCR_TYPO -> "El VIN coincide con el del auto (corregí un carácter mal leído)" to Ok
        VinCheck.MISMATCH -> "El VIN del padrón NO coincide con el del auto conectado" to Crit
        VinCheck.ONLY_PADRON -> "VIN leído desde el padrón" to TextMuted
        VinCheck.ONLY_SCANNER -> "No leí el VIN en la foto; uso el del auto" to TextMuted
        VinCheck.NONE -> return
    }
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Pill("VIN", color)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

@Composable
private fun Candidates(ps: PadronState) {
    var chosen by rememberSaveable(ps.candidates.map { it.catalogoId }) { mutableStateOf(ps.preselected ?: ps.candidates.first().catalogoId) }
    Spacer(Modifier.height(12.dp))
    Text(if (ps.candidates.size > 1) "¿Cuál es tu versión?" else "Versión encontrada", style = MaterialTheme.typography.labelLarge)
    ps.candidates.forEach { c ->
        val selected = c.catalogoId == chosen
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp)
                .border(1.dp, if (selected) Accent else Outline, RoundedCornerShape(12.dp))
                .clickable { chosen = c.catalogoId }.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = { chosen = c.catalogoId })
            Column(Modifier.weight(1f)) {
                Text("${c.make} ${c.model}", fontWeight = FontWeight.SemiBold)
                Text(c.version, style = MaterialTheme.typography.bodySmall, color = TextMuted, maxLines = 2)
                if (c.subtitle.isNotBlank()) Text(c.subtitle, style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
            BodyStyle.fromCode(c.bodyStyle)?.let { Pill(it.label, Accent) }
        }
    }
    if (ps.offline) Text("Sin internet solo puedo reconocer el modelo; la versión exacta se confirma con conexión.", style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 6.dp))
    Spacer(Modifier.height(10.dp))
    Button(
        onClick = { ps.candidates.firstOrNull { it.catalogoId == chosen }?.let { MonitorManager.confirmPadron(it) } },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Es mi auto") }
}
