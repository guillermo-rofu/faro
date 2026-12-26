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
    /** Códigos pendientes de esa sesión (para detectar los que se repiten). */
    val pending: List<String> = emptyList(),
    /** Números clave de la sesión (voltaje en reposo, corrección de mezcla…) para las tendencias. */
    val metrics: Map<String, Double> = emptyMap(),
    /** Nota de cada sistema (nombre del sistema → 0..100). */
    val systems: Map<String, Int> = emptyMap(),
    /** Kilometraje leído en esa sesión (si se pudo). */
    val km: Int? = null,
    /** Estado de la subida al registro: "ok", "off" (compartir apagado), "novin", "short", "fail" o "" (pendiente). */
    val upload: String = "",
)

/** Preferencias del usuario. [shareData] es opt-in: nada se sube sin consentimiento explícito. */
@Serializable
data class AppSettings(
    val shareData: Boolean = false,
    val dashboardKm: Int? = null,
    val kmNext6m: Int = 7_500,
    val hasServiceHistory: Boolean = false,
    val votedPatterns: List<String> = emptyList(),   // patrones de VIN (11 car.) ya confirmados con un padrón desde este teléfono
    val installId: String = "",                      // aleatorio, solo para contar un voto por teléfono
    val theme: String = "auto",                      // auto | light | dark | sun
    val onboarded: Boolean = false,                  // ya vio la bienvenida
    // datos para pedir cotizaciones (se recuerdan para no escribirlos cada vez)
    val contactName: String = "",
    val contactPhone: String = "",
    val comuna: String = "",
)

/** Solicitud de cotización enviada desde este teléfono. El token permite ver ofertas y aceptar: no sale del teléfono. */
@Serializable
data class QuoteRequestRecord(
    val id: String,
    val token: String,
    val carId: String,
    val createdAt: Long,
    val title: String,
    val expiresAt: String = "",
)

/** Un auto del garaje: su ficha, su kilometraje de tablero y su historial de salud. */
@Serializable
data class CarRecord(
    val id: String,
    val profile: VehicleProfile = VehicleProfile(),
    val dashboardKm: Int? = null,
    val kmNext6m: Int = 7_500,
    val hasServiceHistory: Boolean = false,
    val history: List<HealthRecord> = emptyList(),
    val lastSeen: Long = 0,
    /** Huella del auto (protocolo + sensores que entrega), para reconocerlo aunque no entregue el VIN. */
    val fingerprint: String = "",
) {
    val isEmpty: Boolean get() = profile.vin.isBlank() && profile.model.isBlank() && history.isEmpty()

    /** Nombre corto para mostrar: "Mitsubishi Montero 2015". */
    fun title(): String {
        val p = profile
        val name = listOf(p.make.takeIf { it.isNotBlank() && it != "Vehículo" }, p.model.takeIf { it.isNotBlank() }).filterNotNull().joinToString(" ")
        return when {
            name.isBlank() && p.vin.isNotBlank() -> "Auto ${p.vin.takeLast(6)}"
            name.isBlank() -> "Auto nuevo"
            p.year > 0 -> "$name ${p.year}"
            else -> name
        }
    }
}

@Serializable
data class Garage(val cars: List<CarRecord> = emptyList(), val activeId: String = "") {
    val active: CarRecord? get() = cars.firstOrNull { it.id == activeId } ?: cars.firstOrNull()
    fun upsert(c: CarRecord) = copy(cars = if (cars.any { it.id == c.id }) cars.map { if (it.id == c.id) c else it } else cars + c)
    fun byVin(vin: String) = cars.firstOrNull { it.profile.vin.equals(vin, ignoreCase = true) }
    fun byFingerprint(fp: String) = cars.firstOrNull { fp.isNotBlank() && it.fingerprint == fp }
}

/** Persistencia local simple en archivos JSON (sin servidor, sin costo). */
class Store(context: Context) {
    private val dir = context.filesDir
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val profileFile get() = File(dir, "vehicle_profile.json")
    private val historyFile get() = File(dir, "health_history.json")
    private val settingsFile get() = File(dir, "settings.json")
    private val garageFile get() = File(dir, "garage.json")
    private val requestsFile get() = File(dir, "quote_requests.json")

    fun loadRequests(): List<QuoteRequestRecord> =
        runCatching { json.decodeFromString<List<QuoteRequestRecord>>(requestsFile.readText()) }.getOrDefault(emptyList())

    fun saveRequests(list: List<QuoteRequestRecord>) {
        runCatching { requestsFile.writeText(json.encodeToString(list.takeLast(30))) }
    }

    /**
     * Garaje de autos. La primera vez se arma con el auto único de versiones anteriores
     * (ficha, historial y km del tablero), así nadie pierde datos al actualizar.
     */
    fun loadGarage(): Garage {
        runCatching { json.decodeFromString<Garage>(garageFile.readText()) }.getOrNull()
            ?.takeIf { it.cars.isNotEmpty() }?.let { return it }
        val s = loadSettings()
        val first = CarRecord(
            id = newCarId(), profile = loadProfile(), dashboardKm = s.dashboardKm, kmNext6m = s.kmNext6m,
            hasServiceHistory = s.hasServiceHistory, history = loadHistory(), lastSeen = System.currentTimeMillis(),
        )
        return Garage(listOf(first), first.id).also { saveGarage(it) }
    }

    fun saveGarage(g: Garage) {
        runCatching {
            val tmp = File(dir, "garage.json.tmp")
            tmp.writeText(json.encodeToString(g))
            if (!tmp.renameTo(garageFile)) { garageFile.writeText(tmp.readText()); tmp.delete() }
        }
    }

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
        fun newCarId(): String = java.util.UUID.randomUUID().toString().take(8)
    }
}
