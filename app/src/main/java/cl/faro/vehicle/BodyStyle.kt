package cl.faro.vehicle

/**
 * Carrocería para ilustrar el auto. Viene del catálogo de homologación (carroceria_faro), del VIN aprendido
 * o, como respaldo, de la lista local de modelos (assets/catalogo_familias.json).
 */
enum class BodyStyle(val code: String, val label: String) {
    SUV("SUV", "SUV"),
    SEDAN("Sedan", "Sedán"),
    HATCHBACK("Hatchback", "Hatchback"),
    PICKUP("Pickup", "Pickup"),
    OFFROAD("4x4", "Todoterreno 4x4"),
    VAN("Furgon", "Furgón"),
    SPORT("Deportivo", "Deportivo"),
    WAGON("StationWagon", "Station wagon");

    companion object {
        fun fromCode(code: String?): BodyStyle? = entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) }
    }
}

/** Silueta en un lienzo de 340×130 (la misma geometría del diseño en Claude Design). */
data class CarGeometry(
    val body: String, val windows: String, val rays: String,
    val wheel1: Float, val wheel2: Float, val wheelY: Float, val wheelR: Float,
    val lampX: Float, val lampY: Float, val alertX: Float, val alertY: Float, val spare: Boolean,
) {
    companion object {
        const val WIDTH = 340f
        const val HEIGHT = 130f

        fun of(style: BodyStyle?): CarGeometry = when (style ?: BodyStyle.SUV) {
        BodyStyle.SUV -> CarGeometry(
            body = "M28 100 L34 72 Q38 60 54 58 L100 55 L128 30 Q134 24 144 24 L228 24 Q238 24 244 31 L268 55 L292 59 Q306 62 308 76 L310 100 Z",
            windows = "M132 34 L180 34 L180 54 L108 54 Z M188 34 L234 34 L258 54 L188 54 Z",
            rays = "M312 67 L334 67 M312 62 L330 54 M312 72 L330 80",
            wheel1 = 84f, wheel2 = 254f, wheelY = 102f, wheelR = 20f,
            lampX = 296f, lampY = 64f, alertX = 282f, alertY = 70f, spare = false,
        )
        BodyStyle.SEDAN -> CarGeometry(
            body = "M22 100 L26 82 Q30 72 46 70 L94 66 L132 42 Q138 38 148 38 L210 38 Q220 38 228 44 L262 66 L298 70 Q312 72 314 84 L316 100 Z",
            windows = "M138 46 L180 46 L180 64 L108 64 Z M188 46 L214 46 Q220 46 226 50 L244 64 L188 64 Z",
            rays = "M318 77 L340 77 M318 72 L336 64 M318 82 L336 90",
            wheel1 = 80f, wheel2 = 262f, wheelY = 102f, wheelR = 19f,
            lampX = 302f, lampY = 74f, alertX = 288f, alertY = 80f, spare = false,
        )
        BodyStyle.HATCHBACK -> CarGeometry(
            body = "M54 100 L56 66 Q58 50 72 46 L96 38 Q104 34 116 34 L196 34 Q208 34 216 41 L246 62 L282 66 Q296 68 298 80 L300 100 Z",
            windows = "M100 44 L150 44 L150 62 L74 62 L76 54 Z M158 44 L200 44 L226 62 L158 62 Z",
            rays = "M302 75 L324 75 M302 70 L320 62 M302 80 L320 88",
            wheel1 = 98f, wheel2 = 252f, wheelY = 102f, wheelR = 19f,
            lampX = 286f, lampY = 72f, alertX = 272f, alertY = 78f, spare = false,
        )
        BodyStyle.PICKUP -> CarGeometry(
            body = "M20 100 L20 62 L138 62 L146 34 Q148 26 158 26 L214 26 Q224 26 230 34 L252 58 L294 62 Q308 64 310 78 L312 100 Z",
            windows = "M162 36 L196 36 L196 56 L152 56 Z M204 36 L218 36 Q224 36 228 41 L240 56 L204 56 Z M26 68 L132 68 L132 72 L26 72 Z",
            rays = "M314 71 L336 71 M314 66 L332 58 M314 76 L332 84",
            wheel1 = 76f, wheel2 = 258f, wheelY = 102f, wheelR = 21f,
            lampX = 298f, lampY = 68f, alertX = 284f, alertY = 74f, spare = false,
        )
        BodyStyle.OFFROAD -> CarGeometry(
            body = "M38 96 L38 30 Q38 20 48 20 L226 20 Q234 20 238 28 L250 52 L298 56 Q310 58 312 70 L312 96 Z",
            windows = "M52 30 L118 30 L118 52 L52 52 Z M126 30 L194 30 L194 52 L126 52 Z M202 30 L228 30 L240 52 L202 52 Z",
            rays = "M316 65 L338 65 M316 60 L334 52 M316 70 L334 78",
            wheel1 = 92f, wheel2 = 262f, wheelY = 100f, wheelR = 23f,
            lampX = 300f, lampY = 62f, alertX = 286f, alertY = 68f, spare = true,
        )
        BodyStyle.VAN -> CarGeometry(
            body = "M22 100 L22 30 Q22 18 36 18 L236 18 Q250 18 258 28 L286 58 Q306 62 310 76 L312 100 Z",
            windows = "M200 28 L240 28 Q246 28 250 34 L268 56 L200 56 Z",
            rays = "M314 69 L336 69 M314 64 L332 56 M314 74 L332 82",
            wheel1 = 76f, wheel2 = 256f, wheelY = 102f, wheelR = 20f,
            lampX = 298f, lampY = 66f, alertX = 284f, alertY = 72f, spare = false,
        )
            BodyStyle.SPORT -> of(BodyStyle.SEDAN)
            BodyStyle.WAGON -> of(BodyStyle.HATCHBACK)
        }
    }
}
