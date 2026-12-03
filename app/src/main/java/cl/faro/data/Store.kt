package cl.faro.data

import android.content.Context
import cl.faro.vehicle.VehicleProfile
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class HealthRecord(
    val timestamp: Long,
    val score: Int,
    val label: String,
    val topIssue: String? = null,
    val costMin: Long? = null,
    val costMax: Long? = null,
    val dtcs: List<String> = emptyList(),
)

/** Preferencias del usuario. [shareData] es opt-in: nada se sube sin consentimiento explícito. */
@Serializable
data class AppSettings(
    val shareData: Boolean = false,
    val dashboardKm: Int? = null,
    val kmNext6m: Int = 7_500,
    val hasServiceHistory: Boolean = false,
    val votedPatterns: List<String> = emptyList(),   // patrones de VIN (11 car.) ya confirmados con un padrón desde este teléfono
)

/** Persistencia local simple en archivos JSON (sin servidor, sin costo). */
class Store(context: Context) {
    private val dir = context.filesDir
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val profileFile get() = File(dir, "vehicle_profile.json")
    private val historyFile get() = File(dir, "health_history.json")
    private val settingsFile get() = File(dir, "settings.json")

    fun loadSettings(): AppSettings =
        runCatching { json.decodeFromString<AppSettings>(settingsFile.readText()) }.getOrDefault(AppSettings())

    fun saveSettings(s: AppSettings) {
        runCatching { settingsFile.writeText(json.encodeToString(s)) }
    }

    fun loadProfile(): VehicleProfile =
        runCatching { json.decodeFromString<VehicleProfile>(profileFile.readText()) }.getOrDefault(VehicleProfile())

    fun saveProfile(p: VehicleProfile) {
        runCatching { profileFile.writeText(json.encodeToString(p)) }
    }

    fun loadHistory(): List<HealthRecord> =
        runCatching { json.decodeFromString<List<HealthRecord>>(historyFile.readText()) }.getOrDefault(emptyList())

    fun saveHistory(list: List<HealthRecord>) {
        runCatching { historyFile.writeText(json.encodeToString(list.takeLast(MAX_HISTORY))) }
    }

    companion object {
        const val MAX_HISTORY = 300
    }
}
