package cl.faro.diagnosis

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Oferta de un taller adherido para una solicitud de cotización. */
data class OfferItem(val name: String, val partsClp: Long, val laborClp: Long)
data class OfferContact(val phone: String, val address: String, val email: String)
data class Offer(
    val id: String,
    val workshop: String,
    val comuna: String,
    val distanceKm: Double?,
    val totalClp: Long,
    val items: List<OfferItem>,
    val days: Int,
    val pickup: Boolean,
    val message: String,
    val status: String,          // enviada | aceptada | rechazada
    val contact: OfferContact?,  // solo cuando el cliente la aceptó
)

data class RequestStatus(val id: String, val status: String, val expiresAt: String, val offers: List<Offer>) {
    val open: Boolean get() = status == "abierta"
    val accepted: Offer? get() = offers.firstOrNull { it.status == "aceptada" }
}

/**
 * Lo que ve el taller al cotizar: hallazgos, códigos, opinión experta y salud. Sin VIN ni datos personales
 * (el contacto del cliente viaja aparte y queda oculto hasta que acepta una oferta).
 */
object QuotePayload {

    fun build(
        result: AnalysisResult?,
        stored: List<String>,
        pending: List<String>,
        permanent: List<String>,
        expert: ExpertOpinion?,
        modules: List<cl.faro.obd.EcuModule>? = null,
    ): JsonObject = buildJsonObject {
        result?.let { r -> putJsonObject("health") { put("score", r.health.score); put("label", r.health.label) } }
        putJsonArray("findings") {
            result?.findings.orEmpty().take(10).forEach { pf ->
                addJsonObject {
                    put("title", pf.finding.title)
                    put("severity", pf.finding.severity.name)
                    put("system", pf.finding.system.name)
                    putJsonArray("evidence") { pf.finding.evidence.take(4).forEach { add(JsonPrimitive(it)) } }
                    putJsonArray("causes") {
                        pf.causes.take(4).forEach { c ->
                            addJsonObject {
                                put("key", c.repair.key); put("name", c.repair.name); put("probability", c.probability)
                                put("costMin", c.cost.min); put("costMax", c.cost.max)
                            }
                        }
                    }
                }
            }
        }
        putJsonArray("dtcs") {
            listOf(stored to "stored", pending to "pending", permanent to "permanent").forEach { (codes, kind) ->
                codes.distinct().forEach { code ->
                    addJsonObject { put("code", code); put("description", DtcLibrary.lookup(code).description); put("kind", kind) }
                }
            }
            modules.orEmpty().forEach { m ->
                m.activeDtcs.take(8).forEach { d ->
                    addJsonObject { put("code", d.full); put("description", "${m.displayName}: ${d.description}"); put("kind", "module") }
                }
            }
        }
        expert?.let { e ->
            putJsonObject("expert") {
                put("summary", e.summary); put("overall", e.overall)
                putJsonArray("hypotheses") {
                    e.hypotheses.take(5).forEach { h ->
                        addJsonObject {
                            put("title", h.title); put("probability", h.probability); put("severity", h.severity.name)
                            putJsonArray("evidence") { h.evidence.take(4).forEach { add(JsonPrimitive(it)) } }
                            putJsonArray("confirm") { h.confirm.take(3).forEach { add(JsonPrimitive(it)) } }
                            putJsonArray("repairKeys") { h.repairKeys.forEach { add(JsonPrimitive(it)) } }
                        }
                    }
                }
            }
        }
    }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""
    private fun JsonObject.l(k: String) = (this[k] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() } ?: 0L

    fun parseStatus(res: JsonObject): RequestStatus? {
        val id = res.s("id").ifBlank { return null }
        val offers = (res["ofertas"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val contact = (o["contacto"] as? JsonObject)?.let { c -> OfferContact(c.s("telefono"), c.s("direccion"), c.s("email")) }
            Offer(
                id = o.s("id"), workshop = o.s("taller"), comuna = o.s("comuna"),
                distanceKm = (o["distancia_km"] as? JsonPrimitive)?.doubleOrNull,
                totalClp = o.l("total_clp"),
                items = (o["items"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.map { i ->
                    OfferItem(i.s("nombre"), i.l("repuestos_clp"), i.l("mano_obra_clp"))
                } ?: emptyList(),
                days = o.l("plazo_dias").toInt(), pickup = (o["retiro"] as? JsonPrimitive)?.booleanOrNull == true,
                message = o.s("mensaje"), status = o.s("estado"), contact = contact,
            )
        }?.sortedBy { it.totalClp } ?: emptyList()
        return RequestStatus(id, res.s("estado").ifBlank { "abierta" }, res.s("expira"), offers)
    }
}
