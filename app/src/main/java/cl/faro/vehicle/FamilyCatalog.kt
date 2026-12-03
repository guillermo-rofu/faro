package cl.faro.vehicle

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.text.Normalizer

/**
 * Lista liviana de los ~2.000 modelos homologados en Chile (assets/catalogo_familias.json).
 * Funciona sin internet: corrige la marca leída por el OCR, sugiere modelos y da la carrocería para la ilustración.
 */
class FamilyCatalog(val families: List<Family>) {

    data class Family(val make: String, val name: String, val body: BodyStyle?, val from: Int, val to: Int)

    val makes: List<String> = families.map { it.make }.distinct().sorted()

    /** Marca oficial más parecida ("MERCEDES BENZ" → "Mercedes-Benz", "M. BENZ" → "Mercedes-Benz"). */
    fun matchMake(raw: String?): String? {
        val n = key(raw ?: return null)
        if (n.length < 2) return null
        makes.firstOrNull { key(it) == n }?.let { return it }
        ALIASES[n]?.let { a -> makes.firstOrNull { key(it) == a }?.let { return it } }
        return makes.filter { key(it).length >= 3 && (n.startsWith(key(it)) || key(it).startsWith(n)) }.maxByOrNull { it.length }
    }

    /** Familia del catálogo dentro del texto del modelo ("MONTERO 3.2 DID 4X4" → Montero). Prefiere la más larga y vigente ese año. */
    fun matchFamily(make: String?, model: String?, year: Int? = null): Family? {
        val m = make?.let { matchMake(it) } ?: return null
        val text = key(model ?: return null)
        if (text.isEmpty()) return null
        return families.filter { it.make == m && key(it.name).let { k -> k.isNotEmpty() && (text.startsWith(k) || text.contains(k)) } }
            .sortedWith(compareByDescending<Family> { key(it.name).length }.thenByDescending { year == null || year in (it.from - 1)..(it.to + 1) })
            .firstOrNull()
    }

    fun bodyStyleFor(make: String?, model: String?, year: Int? = null): BodyStyle? = matchFamily(make, model, year)?.body

    fun suggest(make: String?, prefix: String, limit: Int = 8): List<String> {
        val m = matchMake(make) ?: return emptyList()
        val p = key(prefix)
        return families.filter { it.make == m && key(it.name).startsWith(p) }.map { it.name }.distinct().take(limit)
    }

    companion object {
        private val ALIASES = mapOf("MBENZ" to "MERCEDESBENZ", "MERCEDES" to "MERCEDESBENZ", "VW" to "VOLKSWAGEN", "CHEVROLETGM" to "CHEVROLET",
            "SSANGYONG" to "KGM", "GREATWALL" to "GREATWALL")

        fun key(s: String): String = Normalizer.normalize(s.uppercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace(Regex("[^A-Z0-9]"), "")

        fun parse(json: String): FamilyCatalog {
            val arr = runCatching { Json.parseToJsonElement(json) as? JsonArray }.getOrNull() ?: return FamilyCatalog(emptyList())
            val list = arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                fun i(k: String) = (o[k] as? JsonPrimitive)?.intOrNull ?: 0
                if (s("marca").isBlank() || s("familia").isBlank()) null
                else Family(s("marca"), s("familia"), BodyStyle.fromCode(s("carroceria")), i("desde"), i("hasta"))
            }
            return FamilyCatalog(list)
        }
    }
}
