package cl.faro.cloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL

/** Un auto del registro general (todos los que compartieron sus chequeos). */
data class MasterCar(
    val id: String,
    val make: String,
    val model: String,
    val year: Int?,
    val fuel: String,
    val checks: Int,
    val lastCheck: String?,
    val score: Int?,
    val km: Int?,
    val codes: List<String>,
) {
    val title: String get() = listOf(make, model).filter { it.isNotBlank() }.joinToString(" ") { cap(it) }.ifBlank { "Vehículo" }
}

/** Un chequeo de un auto del registro. */
data class MasterCheck(
    val date: String,
    val km: Int?,
    val kmSource: String,
    val score: Int?,
    val codes: List<String>,
    val pending: List<String>,
    val findings: List<String>,
    val samples: Int?,
    val appVersion: String,
)

data class MasterCarDetail(val car: MasterCar, val checks: List<MasterCheck>, val repairs: Int, val quotes: Int)

class MasterException(message: String) : Exception(message)

internal fun cap(s: String) = if (s.length <= 3) s.uppercase() else s.split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

/**
 * Modo maestro: el dueño de Faro ve desde la app el registro de todos los autos escaneados.
 * Inicia sesión con su usuario de Supabase y usa las mismas funciones que el centro de control web.
 * La base de datos verifica en cada consulta que la cuenta sea administradora: la app no decide quién entra.
 * La sesión vive solo en memoria (se pide de nuevo al cerrar la app).
 */
class MasterClient(private val baseUrl: String, private val anonKey: String) {

    var accessToken: String? = null
        private set
    var email: String? = null
        private set
    val signedIn: Boolean get() = accessToken != null

    private fun post(path: String, body: JsonObject, bearer: String): Pair<Int, String> {
        val conn = URL("${baseUrl.trimEnd('/')}$path").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 10_000
        conn.readTimeout = 30_000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("apikey", anonKey)
        conn.setRequestProperty("Authorization", "Bearer $bearer")
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        return code to text
    }

    /** Inicia sesión y confirma en la base que la cuenta es administradora. */
    fun signIn(email: String, password: String) {
        if (anonKey.isBlank() || !baseUrl.startsWith("http")) throw MasterException("La app no está conectada a Faro Cloud.")
        val (code, text) = try {
            post("/auth/v1/token?grant_type=password", buildJsonObject { put("email", email.trim()); put("password", password) }, anonKey)
        } catch (e: Exception) {
            throw MasterException("Sin conexión. Revisa internet e intenta de nuevo.")
        }
        if (code !in 200..299) throw MasterException(authError(text))
        val token = (Json.parseToJsonElement(text) as? JsonObject)?.str("access_token")
            ?: throw MasterException("Respuesta inesperada del servidor.")
        accessToken = token
        this.email = email.trim().lowercase()
        val ok = runCatching { rpc("admin_soy_admin") as? JsonPrimitive }.getOrNull()?.content == "true"
        if (!ok) {
            signOut()
            throw MasterException("Esta cuenta no tiene permiso de usuario maestro.")
        }
    }

    fun signOut() { accessToken = null; email = null }

    fun rpc(name: String, args: JsonObject = JsonObject(emptyMap())): JsonElement {
        val token = accessToken ?: throw MasterException("Inicia sesión como usuario maestro.")
        val (code, text) = try { post("/rest/v1/rpc/$name", args, token) } catch (e: Exception) {
            throw MasterException("Sin conexión. Revisa internet e intenta de nuevo.")
        }
        if (code == 401) { signOut(); throw MasterException("La sesión expiró. Vuelve a ingresar.") }
        if (code !in 200..299) throw MasterException(rpcError(text))
        return if (text.isBlank()) JsonNull else Json.parseToJsonElement(text)
    }

    fun cars(query: String = ""): Pair<Int, List<MasterCar>> =
        parseCars(rpc("admin_autos", buildJsonObject { put("p_q", query); put("p_limite", 100); put("p_offset", 0) }))

    fun car(id: String): MasterCarDetail? = parseDetail(rpc("admin_auto", buildJsonObject { put("p_id", id) }))

    /** Devuelve el id del auto con ese VIN (la base calcula la huella; el VIN no se guarda) o null. */
    fun findVin(vin: String): String? =
        (rpc("admin_buscar_vin", buildJsonObject { put("p_vin", vin) }) as? JsonObject)?.str("id")

    companion object {
        fun authError(text: String): String = when {
            "Invalid login credentials" in text -> "Correo o contraseña incorrectos."
            "Email not confirmed" in text -> "Confirma el correo de esta cuenta antes de ingresar."
            "rate limit" in text.lowercase() -> "Demasiados intentos. Espera unos minutos."
            else -> "No se pudo iniciar sesión."
        }

        fun rpcError(text: String): String = when {
            "Solo administradores" in text -> "Esta cuenta no tiene permiso de usuario maestro."
            "17 caracteres" in text -> "El VIN debe tener 17 caracteres."
            else -> "El servidor no respondió como se esperaba."
        }

        fun parseCars(e: JsonElement): Pair<Int, List<MasterCar>> {
            val o = e as? JsonObject ?: return 0 to emptyList()
            val list = (o["autos"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::parseCar) }
            return (o.int("total") ?: list.size) to list
        }

        private fun parseCar(o: JsonObject): MasterCar? {
            val id = o.str("id") ?: return null
            return MasterCar(
                id = id, make = o.str("marca") ?: o.str("make") ?: "", model = o.str("modelo") ?: o.str("model") ?: "",
                year = o.int("anio") ?: o.int("year"), fuel = o.str("combustible") ?: o.str("fuel") ?: "",
                checks = o.int("chequeos") ?: 0, lastCheck = o.str("ultimo"), score = o.int("puntaje"), km = o.int("km"),
                codes = o.strings("codigos"),
            )
        }

        fun parseDetail(e: JsonElement): MasterCarDetail? {
            val o = e as? JsonObject ?: return null
            val a = o["auto"] as? JsonObject ?: return null
            val checks = (o["chequeos"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { c ->
                MasterCheck(
                    date = c.str("fecha") ?: "", km = c.int("km"), kmSource = c.str("fuente_km") ?: "", score = c.int("puntaje"),
                    codes = c.strings("codigos"), pending = c.strings("pendientes"),
                    findings = (c["hallazgos"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("id") },
                    samples = c.int("muestras"), appVersion = c.str("version") ?: "",
                )
            }
            val last = checks.firstOrNull()
            val car = MasterCar(
                id = a.str("id") ?: "", make = a.str("make") ?: "", model = a.str("model") ?: "", year = a.int("year"),
                fuel = a.str("fuel") ?: "", checks = checks.size, lastCheck = last?.date, score = last?.score,
                km = checks.firstNotNullOfOrNull { it.km }, codes = last?.let { it.codes + it.pending }.orEmpty(),
            )
            return MasterCarDetail(car, checks, (o["reparaciones"] as? JsonArray)?.size ?: 0, (o["cotizaciones"] as? JsonArray)?.size ?: 0)
        }

        private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
        private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.doubleOrNull?.toInt() }
        private fun JsonObject.strings(k: String): List<String> = (this[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
    }
}
