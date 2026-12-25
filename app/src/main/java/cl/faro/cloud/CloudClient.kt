package cl.faro.cloud

import cl.faro.diagnosis.AnalysisInput
import cl.faro.diagnosis.AnalysisResult
import cl.faro.diagnosis.CostEstimator
import cl.faro.diagnosis.MarketPrice
import cl.faro.diagnosis.PartOffer
import cl.faro.diagnosis.PriceSource
import cl.faro.diagnosis.RepairCatalog
import cl.faro.diagnosis.RuleEngine
import cl.faro.obd.Sensor
import cl.faro.purchase.CloudForecast
import cl.faro.purchase.CloudForecastItem
import cl.faro.diagnosis.ExpertHypothesis
import cl.faro.diagnosis.QuotePayload
import cl.faro.diagnosis.RequestStatus
import cl.faro.diagnosis.ExpertOpinion
import cl.faro.diagnosis.Severity
import cl.faro.vehicle.CatalogCandidate
import cl.faro.vehicle.VehicleProfile
import cl.faro.vehicle.VoteResult
import cl.faro.vehicle.VinLookup
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Cliente del backend Faro (Supabase Edge Functions). La API key de Gemini NUNCA está en la app:
 * la app solo conoce la URL del proyecto y la clave pública "anon" de Supabase.
 * Si no está configurado o no hay internet, todo cae a la estimación local.
 */
class CloudClient(private val baseUrl: String, private val anonKey: String) {

    /** https en producción; http solo para desarrollo local (`supabase functions serve`, emulador 10.0.2.2). */
    val enabled: Boolean
        get() = anonKey.isNotBlank() && (
            baseUrl.startsWith("https://") ||
                listOf("http://localhost", "http://127.0.0.1", "http://10.0.2.2").any { baseUrl.startsWith(it) }
            )

    private fun call(function: String, body: JsonObject, timeoutMs: Int = 60_000): JsonObject? {
        if (!enabled) return null
        return try {
            val conn = URL("${baseUrl.trimEnd('/')}/functions/v1/$function").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $anonKey")
            conn.setRequestProperty("apikey", anonKey)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return null
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            Json.parseToJsonElement(text) as? JsonObject
        } catch (e: Exception) {
            null
        }
    }

    /** Como [call], pero devuelve también el cuerpo de una respuesta de error (para mostrar el motivo). */
    private fun callWithError(function: String, body: JsonObject, timeoutMs: Int): Pair<Int, JsonObject?> {
        if (!enabled) return 0 to null
        return try {
            val conn = URL("${baseUrl.trimEnd('/')}/functions/v1/$function").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $anonKey")
            conn.setRequestProperty("apikey", anonKey)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to (runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull())
        } catch (e: Exception) {
            0 to null
        }
    }

    // ---------------- Cotizaciones de talleres (función "solicitudes") ----------------

    data class CreatedRequest(val id: String, val token: String, val expiresAt: String)

    /** Crea una solicitud. La ubicación ya viene redondeada (~1 km); si es null, el servidor usa el centro de la comuna. */
    fun requestQuotes(
        profile: VehicleProfile, km: Int?, diagnosis: JsonObject, note: String, name: String, phone: String,
        lat: Double?, lng: Double?, comuna: String, device: String,
    ): Pair<CreatedRequest?, String> {
        val body = buildJsonObject {
            put("action", "create")
            put("vehicle", buildJsonObject {
                vehicleJson(profile).forEach { (k, v) -> put(k, v) }
                put("trim", profile.trim)
                km?.let { put("km", it) }
            })
            put("diagnosis", diagnosis)
            put("note", note.take(500))
            put("contact", buildJsonObject { put("name", name); put("phone", phone) })
            if (lat != null && lng != null) put("location", buildJsonObject { put("lat", lat); put("lng", lng) })
            put("comuna", comuna)
            put("device", device)
        }
        val (code, res) = callWithError("solicitudes", body, 30_000)
        if (code in 200..299 && res != null && res.str("id").isNotBlank()) return CreatedRequest(res.str("id"), res.str("token"), res.str("expira")) to ""
        return null to (res?.str("error")?.ifBlank { null } ?: if (code == 0) "Sin conexión con el servidor de Faro." else "No se pudo enviar (HTTP $code).")
    }

    fun requestStatus(id: String, token: String): Pair<RequestStatus?, String> = requestAction("offers", id, token)

    fun acceptOffer(id: String, token: String, offerId: String): Pair<RequestStatus?, String> = requestAction("accept", id, token) { put("offerId", offerId) }

    fun cancelRequest(id: String, token: String): Boolean {
        val (code, res) = callWithError("solicitudes", buildJsonObject { put("action", "cancel"); put("id", id); put("token", token) }, 20_000)
        return code in 200..299 && (res?.get("ok") as? JsonPrimitive)?.booleanOrNull == true
    }

    private fun requestAction(action: String, id: String, token: String, extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): Pair<RequestStatus?, String> {
        val body = buildJsonObject { put("action", action); put("id", id); put("token", token); extra() }
        val (code, res) = callWithError("solicitudes", body, 20_000)
        if (code in 200..299 && res != null) QuotePayload.parseStatus(res)?.let { return it to "" }
        return null to (res?.str("error")?.ifBlank { null } ?: if (code == 0) "Sin conexión." else "Error HTTP $code")
    }

    /** Opinión del mecánico experto (IA) sobre el resumen de la sesión. Devuelve la opinión o el motivo del fallo. */
    fun expertDiagnosis(profile: VehicleProfile, km: Int?, summary: JsonObject): Pair<ExpertOpinion?, String> {
        val body = buildJsonObject {
            put("vehicle", vehicleJson(profile))
            km?.let { put("km", it) }
            put("summary", summary)
        }
        val (code, res) = callWithError("expert-diagnosis", body, 100_000)
        if (code in 200..299 && res != null) parseExpert(res, System.currentTimeMillis())?.let { return it to "" }
        val why = res?.str("aiStatus")?.ifBlank { null } ?: res?.str("error")?.ifBlank { null }
        return null to when {
            code == 0 -> "Sin conexión con el servidor de Faro."
            code == 404 -> "Falta crear la función expert-diagnosis en Supabase."
            why != null -> "La IA no pudo responder: $why."
            else -> "La IA no pudo responder (HTTP $code)."
        }
    }

    /** Lo que el dueño escribió, traducido por la IA a los síntomas que Faro sabe vigilar. */
    fun triageSymptoms(profile: VehicleProfile, text: String): Pair<cl.faro.diagnosis.SymptomTriage?, String> {
        val body = buildJsonObject { put("mode", "triage"); put("vehicle", vehicleJson(profile)); put("text", text.take(600)) }
        val (code, res) = callWithError("expert-diagnosis", body, 45_000)
        if (code in 200..299 && res != null) {
            val ids = (res["symptoms"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()
            val questions = (res["questions"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()
            return cl.faro.diagnosis.SymptomTriage(
                ids.filter { cl.faro.diagnosis.Symptoms.byId(it) != null }, res.str("summary"), questions,
                res.str("outside"), (res["urgent"] as? JsonPrimitive)?.content == "true", fromAi = true,
            ) to ""
        }
        return null to when (code) { 0 -> "Sin conexión con el servidor de Faro."; 404 -> "Falta crear la función expert-diagnosis en Supabase."; else -> "La IA no pudo responder." }
    }

    /** Precios de mercado (cotizaciones reales > IA con búsqueda web > referencia) para varias reparaciones. */
    fun estimatePrices(profile: VehicleProfile, repairKeys: Collection<String>, currentYear: Int, region: String = "Santiago"): Map<String, MarketPrice> {
        if (repairKeys.isEmpty()) return emptyMap()
        val body = buildJsonObject {
            put("vehicle", vehicleJson(profile))
            put("region", region)
            putJsonArray("repairs") {
                repairKeys.take(10).forEach { key ->
                    val item = RepairCatalog[key]
                    val ref = CostEstimator.price(item, profile, currentYear)
                    addJsonObject {
                        put("key", key)
                        put("name", item.name)
                        put("refMin", ref.min)
                        put("refMax", ref.max)
                    }
                }
            }
        }
        val res = call("estimate-price", body, 100_000) ?: return emptyMap()
        return parsePrices(res)
    }

    fun forecast(profile: VehicleProfile, odometerKm: Int, kmNext6m: Int, hasHistory: Boolean, region: String = "Santiago"): CloudForecast? {
        val body = buildJsonObject {
            put("vehicle", vehicleJson(profile))
            put("odometerKm", odometerKm)
            put("kmNext6m", kmNext6m)
            put("hasServiceHistory", hasHistory)
            put("region", region)
        }
        val res = call("forecast", body, 90_000) ?: return null
        return parseForecast(res)
    }

    /** Ficha técnica desde el VIN (NHTSA + Gemini). El backend solo usa el patrón del VIN, nunca el número de serie. */
    fun vehicleInfo(vin: String, hintMake: String = "", hintYear: Int? = null, refresh: Boolean = false): VinLookup? {
        if (vin.length != 17) return null
        val body = buildJsonObject {
            put("vin", vin.uppercase())
            if (refresh) put("refresh", true)
            if (hintMake.isNotBlank()) put("hintMake", hintMake)
            hintYear?.let { put("hintYear", it) }
        }
        return call("vehicle-info", body, 100_000)?.let { parseVehicleInfo(it) }
    }

    /** Versiones del catálogo oficial que calzan con el texto del padrón. */
    fun searchCatalog(make: String, text: String, year: Int?): List<CatalogCandidate>? {
        val body = buildJsonObject {
            put("action", "search")
            put("make", make)
            put("text", text)
            year?.let { put("year", it) }
            put("limit", 6)
        }
        return call("vehicle-catalog", body, 30_000)?.let { parseCandidates(it) }
    }

    /** Voto: este patrón de VIN (11 caracteres, sin número de serie) corresponde a esa versión del catálogo. */
    fun confirmVehicle(vin: String, catalogoId: Int, year: Int?, voter: String, source: String = "padron"): VoteResult? {
        if (vin.length < 11) return null
        val body = buildJsonObject {
            put("action", "confirm")
            put("vinPattern", vin.uppercase().take(11))
            put("catalogoId", catalogoId)
            year?.let { put("year", it) }
            put("source", source)
            put("voter", voter)
        }
        val res = call("vehicle-catalog", body, 30_000) ?: return null
        if ((res["ok"] as? JsonPrimitive)?.booleanOrNull != true) return null
        return VoteResult(res.long("votes").toInt(), res.long("total").toInt(), (res["confirmed"] as? JsonPrimitive)?.booleanOrNull == true)
    }

    fun ingest(profile: VehicleProfile, input: AnalysisInput, result: AnalysisResult, odometerKm: Int?, odometerSource: String, appVersion: String): Boolean {
        if (profile.vin.length != 17) return false
        val body = buildJsonObject {
            put("consent", true)
            put("vinHash", vinHash(profile.vin))
            put("vehicle", vehicleJson(profile))
            put("session", SessionSummary.build(input, result, odometerKm, odometerSource, appVersion))
        }
        return call("ingest-session", body)?.get("ok")?.let { (it as? JsonPrimitive)?.booleanOrNull } == true
    }

    companion object {
        private const val VIN_SALT = "faro-v1"

        fun voterHash(installId: String): String =
            MessageDigest.getInstance("SHA-256").digest(("faro-voter-v1" + installId).toByteArray())
                .joinToString("") { "%02x".format(it) }

        fun vinHash(vin: String): String =
            MessageDigest.getInstance("SHA-256").digest((VIN_SALT + vin.uppercase()).toByteArray())
                .joinToString("") { "%02x".format(it) }

        fun vehicleJson(p: VehicleProfile): JsonObject = buildJsonObject {
            put("make", p.make)
            put("model", p.model)
            if (p.year > 0) put("year", p.year)
            put("fuel", p.fuel.name)
            put("displacementL", p.displacementL)
            put("aspiration", p.aspiration.name)
        }

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""
        private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() } ?: 0L
        private fun JsonObject.dbl(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull ?: 0.0
        private fun JsonObject.strList(k: String) = (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()

        fun parsePrices(res: JsonObject): Map<String, MarketPrice> {
            val arr = res["prices"] as? JsonArray ?: return emptyMap()
            return arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val source = when (o.str("source")) {
                    "quotes" -> PriceSource.QUOTES
                    "ai" -> PriceSource.AI
                    else -> PriceSource.LOCAL
                }
                val key = o.str("key")
                val min = o.long("minClp")
                val max = o.long("maxClp")
                val parts = (o["parts"] as? JsonArray)?.mapNotNull { pe ->
                    val po = pe as? JsonObject ?: return@mapNotNull null
                    val url = po.str("url").takeIf { it.startsWith("https://") } ?: ""
                    val price = po.long("priceClp")
                    if (po.str("name").isBlank() || price <= 0) null
                    else PartOffer(po.str("name"), po.str("brand"), po.str("partNumber"), price, po.str("store"), url,
                        (po["verified"] as? JsonPrimitive)?.booleanOrNull == true)
                }.orEmpty()
                val labor = (o["laborHours"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 }
                if (key.isBlank() || min <= 0 || max < min) null
                else MarketPrice(key, min, max, source, o.str("confidence"), o.str("notes"), o.strList("sources"), labor, parts)
            }.associateBy { it.key }
        }

        fun parseVehicleInfo(res: JsonObject): VinLookup? {
            fun s(k: String) = res.str(k).takeIf { it.isNotBlank() }
            fun i(k: String) = (res[k] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }?.toInt()
            fun d(k: String) = (res[k] as? JsonPrimitive)?.doubleOrNull
            val sources = (res["fieldSources"] as? JsonObject)?.mapNotNull { (k, v) ->
                (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { k to it }
            }?.toMap() ?: emptyMap()
            val info = VinLookup(
                make = s("make"), model = s("model"), trim = s("trim"), year = i("year"), bodyType = s("bodyType"),
                engine = s("engine"), displacementL = d("displacementL"), cylinders = i("cylinders"), fuel = s("fuel"),
                turbo = (res["turbo"] as? JsonPrimitive)?.booleanOrNull, transmission = s("transmission"), drive = s("drive"),
                timingDrive = s("timingDrive") ?: "unknown", plantCountry = s("plantCountry"), fieldSources = sources,
                aiConfidence = s("aiConfidence"), sources = res.strList("sources"),
                aiStatus = s("aiStatus") ?: "not_needed",
                bodyStyle = s("bodyStyle"), catalogoId = i("catalogoId")?.takeIf { it > 0 },
            )
            return info.takeIf { it.hasAnyData }
        }

        fun parseExpert(res: JsonObject, now: Long): ExpertOpinion? {
            val hyps = (res["hypotheses"] as? JsonArray)?.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val title = o.str("title")
                if (title.isBlank()) null else ExpertHypothesis(
                    title = title, system = o.str("system"), probability = o.dbl("probability").coerceIn(0.0, 1.0),
                    severity = runCatching { Severity.valueOf(o.str("severity")) }.getOrDefault(Severity.WATCH),
                    urgency = o.str("urgency").ifBlank { "monitorear" },
                    evidence = o.strList("evidence"), against = o.strList("against"), confirm = o.strList("confirm"),
                    repairKeys = o.strList("repairKeys").filter { it in RepairCatalog.items },
                )
            } ?: return null
            val summary = res.str("summary")
            if (summary.isBlank() && hyps.isEmpty()) return null
            return ExpertOpinion(
                summary = summary, overall = res.str("overall").ifBlank { "regular" }, confidence = res.str("confidence").ifBlank { "media" },
                hypotheses = hyps, normalForModel = res.strList("normalForModel"), checks = res.strList("checks"),
                suggestedTests = res.strList("suggestedTests"), dataGaps = res.strList("dataGaps"), model = res.str("model"), createdAt = now,
                patternReview = (res["patternReview"] as? JsonArray)?.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val id = o.str("id")
                    val verdict = o.str("verdict")
                    if (id.isBlank() || verdict !in setOf("confirma", "descarta", "duda")) null
                    else cl.faro.diagnosis.PatternReview(id, verdict, o.str("reason"))
                } ?: emptyList(),
                story = (res["story"] as? JsonObject)?.let { o ->
                    cl.faro.diagnosis.ExpertStory(
                        headline = o.str("headline"), noticed = o.str("noticed"), meaning = o.str("meaning"),
                        risk = o.str("risk"), advice = o.str("advice"), light = o.str("light").ifBlank { "amarillo" },
                    ).takeIf { it.headline.isNotBlank() && it.noticed.isNotBlank() }
                },
            )
        }

        fun parseCandidates(res: JsonObject): List<CatalogCandidate> =
            (res["candidates"] as? JsonArray)?.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = o.long("catalogoId").toInt()
                if (id <= 0 || o.str("model").isBlank()) null
                else CatalogCandidate(
                    catalogoId = id, make = o.str("make"), model = o.str("model"), version = o.str("version"),
                    bodyStyle = o.str("bodyStyle").ifBlank { null }, fuel = o.str("fuel").ifBlank { null },
                    displacementL = (o["displacementL"] as? JsonPrimitive)?.doubleOrNull,
                    transmission = o.str("transmission").ifBlank { null }, drive = o.str("drive").ifBlank { null },
                    homologationYear = o.long("homologationYear").toInt().takeIf { it > 0 }, score = o.dbl("score"),
                )
            } ?: emptyList()

        fun parseForecast(res: JsonObject): CloudForecast? {
            if (res.str("source") != "ai") return null
            fun items(k: String) = (res[k] as? JsonArray)?.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val min = o.long("minClp")
                val max = o.long("maxClp")
                val name = o.str("name")
                if (name.isBlank() || min <= 0 || max < min) null
                else CloudForecastItem(o.str("key").ifBlank { "other" }, name, o.dbl("probability").coerceIn(0.0, 1.0), min, max, o.str("reason"))
            } ?: emptyList()
            return CloudForecast(items("maintenance"), items("knownIssues"), res.str("timingDrive").ifBlank { "unknown" }, res.str("notes"), res.strList("sources"))
        }
    }
}

/** Resumen compacto y anónimo de una sesión para el dataset (sin datos crudos ni ubicación). */
object SessionSummary {
    private val keySensors = listOf(
        Sensor.RPM, Sensor.COOLANT_TEMP, Sensor.STFT_B1, Sensor.LTFT_B1, Sensor.MAF, Sensor.MAP,
        Sensor.ENGINE_LOAD, Sensor.TIMING_ADVANCE, Sensor.O2_B1S1, Sensor.O2_B1S2, Sensor.BATTERY_VOLTAGE, Sensor.INTAKE_TEMP,
    )

    fun build(input: AnalysisInput, result: AnalysisResult, odometerKm: Int?, odometerSource: String, appVersion: String): JsonObject {
        val v = RuleEngine.View(input)
        fun statsFor(list: List<cl.faro.diagnosis.Sample>): JsonObject = buildJsonObject {
            keySensors.forEach { s ->
                v.stats(list, s, 10)?.let { st ->
                    putJsonObject(s.name) {
                        put("mean", round(st.mean)); put("std", round(st.std)); put("min", round(st.min)); put("max", round(st.max)); put("n", st.n)
                    }
                }
            }
        }
        return buildJsonObject {
            odometerKm?.let { put("odometerKm", it) }
            put("odometerSource", odometerSource)
            put("healthScore", result.health.score)
            put("confidence", result.health.confidence.name)
            put("dtcsStored", buildJsonArray { input.storedDtcs.forEach { add(it) } })
            put("dtcsPending", buildJsonArray { input.pendingDtcs.forEach { add(it) } })
            put("sampleCount", result.sampleCount)
            put("appVersion", appVersion)
            putJsonArray("findings") {
                result.findings.forEach { pf ->
                    addJsonObject {
                        put("id", pf.finding.id)
                        put("severity", pf.finding.severity.name)
                        put("confidence", round(pf.finding.confidence))
                        pf.finding.dtc?.let { put("dtc", it) }
                        putJsonArray("causes") {
                            pf.causes.forEach { c -> addJsonObject { put("key", c.repair.key); put("p", round(c.probability)) } }
                        }
                    }
                }
            }
            putJsonObject("sensorStats") {
                put("warmIdle", statsFor(v.warmIdle))
                put("cruise", statsFor(v.cruise))
                put("runningMinutes", round(v.runningMinutes))
            }
        }
    }

    private fun round(d: Double) = Math.round(d * 1000) / 1000.0
}
