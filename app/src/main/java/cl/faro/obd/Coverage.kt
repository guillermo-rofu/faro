package cl.faro.obd

/**
 * Cobertura: qué datos declara entregar el auto (modo 01) y cuáles interpreta Faro.
 * Sirve para responder "¿se nos queda algo fuera?" auto por auto.
 */
data class Coverage(val decoded: List<Sensor>, val info: List<Int>, val pending: List<Pair<Int, String>>) {
    val totalSupported: Int get() = decoded.map { it.pid }.distinct().size + info.size + pending.size
    val totalRead: Int get() = decoded.map { it.pid }.distinct().size + info.size

    companion object {
        /** PIDs de soporte (máscaras) y de información que no son mediciones. */
        private val SUPPORT = setOf(0x00, 0x20, 0x40, 0x60, 0x80, 0xA0, 0xC0, 0xE0)
        private val INFO = mapOf(
            0x01 to "Estado de monitores y check engine",
            0x13 to "Sondas O2 instaladas", 0x1D to "Sondas O2 instaladas",
            0x1C to "Norma OBD del auto", 0x41 to "Monitores del ciclo actual",
        )

        fun of(supportedPids: Set<Int>): Coverage {
            val decoded = Sensor.entries.filter { it.pid > 0 && it.pid in supportedPids }
            val decodedPids = decoded.map { it.pid }.toSet()
            val info = supportedPids.filter { it in INFO }.sorted()
            val pending = supportedPids
                .filter { it !in SUPPORT && it !in decodedPids && it !in INFO }
                .sorted()
                .map { it to (NAMES[it] ?: "Dato estándar 0x%02X".format(it)) }
            return Coverage(decoded, info, pending)
        }

        /** Nombres SAE J1979 de PIDs que Faro aún no interpreta (para mostrarlos y priorizarlos). */
        val NAMES = mapOf(
            0x02 to "Código que guardó la foto de falla", 0x12 to "Aire secundario", 0x16 to "Sonda O2 B1S3", 0x17 to "Sonda O2 B1S4",
            0x1A to "Sonda O2 B2S3", 0x1B to "Sonda O2 B2S4", 0x1E to "Toma de fuerza (PTO)", 0x25 to "Lambda sonda 2", 0x26 to "Lambda sonda 3",
            0x27 to "Lambda sonda 4", 0x28 to "Lambda sonda 5", 0x29 to "Lambda sonda 6", 0x2A to "Lambda sonda 7", 0x2B to "Lambda sonda 8",
            0x35 to "Lambda sonda 2 (corriente)", 0x36 to "Lambda sonda 3 (corriente)", 0x37 to "Lambda sonda 4 (corriente)",
            0x38 to "Lambda sonda 5 (corriente)", 0x39 to "Lambda sonda 6 (corriente)", 0x3A to "Lambda sonda 7 (corriente)",
            0x3B to "Lambda sonda 8 (corriente)", 0x3D to "Temp. catalizador B2S1", 0x3F to "Temp. catalizador B2S2",
            0x48 to "Posición acelerador C", 0x4B to "Pedal acelerador F", 0x4F to "Valores máximos de sensores", 0x50 to "MAF máximo",
            0x53 to "Presión EVAP absoluta", 0x54 to "Presión EVAP", 0x55 to "Corrección O2 secundaria B1", 0x56 to "Corrección O2 secundaria B1 (largo)",
            0x57 to "Corrección O2 secundaria B2", 0x58 to "Corrección O2 secundaria B2 (largo)", 0x5A to "Pedal relativo",
            0x5F to "Norma de emisiones", 0x64 to "Torque por puntos", 0x65 to "Entradas/salidas auxiliares", 0x66 to "MAF (sensores A/B)",
            0x67 to "Temp. refrigerante (sensores A/B)", 0x68 to "Temp. admisión (sensores A/B)", 0x69 to "EGR (detalle)",
            0x6A to "Admisión diésel", 0x6B to "Temp. EGR", 0x6C to "Mariposa (detalle)", 0x6D to "Presión de combustible (detalle)",
            0x6E to "Presión de inyección", 0x6F to "Presión de entrada al turbo", 0x71 to "Geometría variable del turbo",
            0x72 to "Wastegate", 0x73 to "Presión de escape", 0x74 to "RPM del turbo", 0x75 to "Temp. del turbo A", 0x76 to "Temp. del turbo B",
            0x77 to "Temp. intercooler", 0x79 to "Temp. gases de escape B2", 0x7B to "Filtro de partículas B2", 0x7D to "Área NTE NOx",
            0x7E to "Área NTE partículas", 0x7F to "Tiempo de motor (detalle)", 0x81 to "Tiempo con AECD", 0x83 to "Sensor NOx",
            0x84 to "Temp. superficie colector", 0x85 to "Sistema de urea (AdBlue)", 0x86 to "Sensor de partículas", 0x88 to "Inducción SCR",
            0x8B to "Postratamiento diésel", 0x8C to "Sonda O2 banda ancha", 0x8D to "Posición mariposa G", 0x8E to "Torque de fricción",
            0x8F to "Sensor de partículas (detalle)", 0x9A to "Sistema híbrido/eléctrico", 0x9B to "Diésel: urea", 0x9C to "Sonda O2 (detalle)",
            0x9D to "Tasa de inyección", 0x9E to "Flujo de gases de escape", 0x9F to "Uso de combustible", 0xA2 to "Cilindros: tasa de combustible",
            0xA3 to "Presión EVAP (detalle)", 0xA4 to "Marcha de la transmisión", 0xA5 to "Dosificación de urea", 0xA7 to "Sensor NOx (detalle)",
            0xA8 to "Sensor NOx corregido", 0xA9 to "ABS habilitado",
        )
    }
}
