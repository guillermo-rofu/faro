package cl.faro.obd

/**
 * Protocolo ELM327 sobre cualquier [ObdTransport].
 * Funciona con el KONNWEI KW905 (ELM327 v1.5) y adaptadores compatibles.
 */
class Elm327(private val transport: ObdTransport) {

    companion object {
        /** Direcciones de diagnóstico físicas en CAN 11 bits (respuesta = pedido + 8). 7DF es la funcional: se omite. */
        val DEFAULT_SCAN_IDS: List<Int> = (0x700..0x7F7).filter { it != 0x7DF && it !in 0x7E8..0x7EF }
    }

    var adapterVersion: String = ""
        private set
    var protocolDescription: String = ""
        private set
    var isCan: Boolean = true
        private set
    /** Nombre del adaptador (p.ej. "OBDLink MX+") y si tiene chip STN (OBDLink): más rápido y con comandos extendidos. */
    var adapterName: String = ""
        private set
    var isStn: Boolean = false
        private set
    /** Número de protocolo ELM (6 = CAN 11 bits 500k, 8 = CAN 11 bits 250k, 7/9 = 29 bits). */
    var protocolNumber: Char = '0'
        private set
    private var multiPidOk = true
    private var multiPidFailures = 0

    suspend fun initialize() {
        val reset = transport.send("ATZ", 4_000)
        adapterVersion = ElmParser.cleanLines(reset).firstOrNull { it.contains("ELM") } ?: "ELM327"
        // Eco off, sin saltos de línea, espacios on, sin headers, timing adaptativo, protocolo automático
        for (cmd in listOf("ATE0", "ATL0", "ATS1", "ATH0", "ATAT1", "ATSP0")) {
            runCatching { transport.send(cmd, 1_500) }
        }
        // El primer 0100 dispara la búsqueda de protocolo: puede tardar varios segundos
        val probe = transport.send("0100", 15_000).uppercase()
        if (probe.contains("UNABLE TO CONNECT") || probe.contains("CAN ERROR") ||
            probe.contains("BUS INIT") && probe.contains("ERROR")
        ) {
            throw ObdException("El adaptador no logra comunicarse con el auto. Verifica que el contacto esté en ON o el motor encendido.")
        }
        protocolDescription = ElmParser.cleanLines(transport.send("ATDP", 1_500)).firstOrNull() ?: ""
        val dpn = ElmParser.cleanLines(transport.send("ATDPN", 1_500)).firstOrNull()?.removePrefix("A") ?: ""
        protocolNumber = dpn.firstOrNull() ?: '0'
        isCan = dpn.firstOrNull()?.let { it in '6'..'9' || it in 'A'..'C' } ?: true
        detectAdapter()
    }

    /** Los OBDLink (chip STN) responden a STI; los clones ELM327 contestan "?". */
    private suspend fun detectAdapter() {
        val sti = runCatching { ElmParser.cleanLines(transport.send("STI", 1_500)).firstOrNull() }.getOrNull().orEmpty()
        isStn = sti.contains("STN")
        adapterName = if (isStn) {
            val di = runCatching { ElmParser.cleanLines(transport.send("STDI", 1_500)).firstOrNull() }.getOrNull().orEmpty()
            prettyAdapter(di.ifBlank { sti })
        } else adapterVersion.ifBlank { "ELM327" }
    }

    private fun prettyAdapter(raw: String): String {
        val r = raw.uppercase()
        return when {
            r.contains("MX+") || r.contains("MXP") || r.contains("MX PLUS") -> "OBDLink MX+"
            r.contains("OBDLINK") -> raw.substringBefore(" R").trim()
            else -> raw
        }
    }

    /** Lectura rápida: hasta 6 PIDs por pedido (solo CAN y adaptadores STN; si falla, vuelve a uno por uno). */
    val canBatch: Boolean get() = isCan && isStn && multiPidOk

    suspend fun readMany(sensors: List<Sensor>): Map<Sensor, Double> {
        val out = mutableMapOf<Sensor, Double>()
        var timeouts = 0
        val obd = sensors.filter { it.pid > 0 }
        suspend fun single(s: Sensor) {
            try { readSensor(s)?.let { out[s] = it } } catch (e: ObdTimeoutException) { timeouts++ }
        }
        if (Sensor.BATTERY_VOLTAGE in sensors) {
            try { readAdapterVoltage()?.let { out[Sensor.BATTERY_VOLTAGE] = it } } catch (e: ObdTimeoutException) { timeouts++ }
        }
        if (!canBatch) {
            for (s in obd) single(s)
        } else {
            val byPid = obd.groupBy { it.pid }
            for (chunk in byPid.keys.chunked(6)) {
                val raw = try {
                    transport.send("01" + chunk.joinToString("") { "%02X".format(it) }, 3_000)
                } catch (e: ObdTimeoutException) {
                    null
                }
                val got = raw?.let { ElmParser.parseMultiPid(it, chunk.associateWith { pid -> byPid.getValue(pid).first().bytes }) }.orEmpty()
                if (got.isEmpty()) {
                    // este auto no responde bien a varios sensores por pedido: se vuelve a leer de a uno
                    multiPidFailures += if (raw == null) 2 else 1
                    if (multiPidFailures >= 3) multiPidOk = false
                    for (pid in chunk) for (s in byPid.getValue(pid)) single(s)
                    continue
                }
                multiPidFailures = 0
                for ((pid, data) in got) for (s in byPid.getValue(pid)) runCatching { s.decode(data) }.getOrNull()?.let { out[s] = it }
            }
        }
        // solo es una falla de comunicación si no llegó nada y hubo silencios
        if (out.isEmpty() && timeouts > 0) throw ObdTimeoutException("lectura de sensores")
        return out
    }

    /** ¿El escáner mismo responde? (distingue "se cortó el escáner" de "el auto dejó de contestar"). */
    suspend fun adapterAlive(): Boolean = runCatching { transport.send("ATRV", 2_000).isNotBlank() }.getOrDefault(false)

    /** Vuelve a buscar la comunicación con el auto sin reiniciar el escáner. */
    suspend fun reconnectCar(): Boolean {
        restoreObd()
        runCatching { transport.send("ATSP0", 1_500) }
        val probe = runCatching { transport.send("0100", 15_000).uppercase() }.getOrDefault("")
        return probe.contains("41 00") || probe.contains("4100")
    }

    // ---------------- Modo 08: prueba del sistema EVAP (única prueba de actuador estandarizada en OBD2) ----------------

    /** ¿El auto permite pedir la prueba de fugas EVAP (modo 08, TID 01)? */
    suspend fun evapTestSupported(): Boolean {
        val raw = runCatching { transport.send("0800", 3_000) }.getOrDefault("")
        for (line in ElmParser.cleanLines(raw)) {
            val b = ElmParser.lineToBytes(line) ?: continue
            for (i in 0 until b.size - 5) if (b[i] == 0x48 && b[i + 1] == 0x00) return (b[i + 2] and 0x80) != 0
        }
        return false
    }

    /** Pide al auto que ejecute la prueba de fugas EVAP. true = la ECU aceptó (el resultado aparece luego en modo 06). */
    suspend fun runEvapTest(): Boolean {
        val raw = runCatching { transport.send("0801", 5_000) }.getOrDefault("")
        return ElmParser.cleanLines(raw).mapNotNull { ElmParser.lineToBytes(it) }.any { b ->
            (0 until b.size - 1).any { b[it] == 0x48 && b[it + 1] == 0x01 }
        }
    }

    /** Borra códigos del motor y apaga el check engine (modo 04). También reinicia los autodiagnósticos. */
    suspend fun clearEngineCodes(): Boolean {
        val raw = runCatching { transport.send("04", 5_000) }.getOrDefault("")
        return ElmParser.cleanLines(raw).mapNotNull { ElmParser.lineToBytes(it) }.any { b -> b.contains(0x44) }
    }

    // ---------------- Escaneo de módulos (UDS / KWP2000 sobre CAN 11 bits), solo lectura ----------------

    /** El escaneo de módulos funciona en CAN de 11 bits (la mayoría de los autos 2008+). */
    val canScanModules: Boolean get() = protocolNumber == '6' || protocolNumber == '8'

    /**
     * Busca todas las computadoras del auto (motor, transmisión, ABS, airbag, carrocería, tablero…) en las direcciones
     * de diagnóstico 0x700–0x7F7 y lee su nombre y sus códigos de falla.
     * Solo usa servicios de LECTURA: TesterPresent (3E), ReadDataByIdentifier (22) y ReadDTCInformation (19/18).
     * Nunca entra en sesiones de programación, no desbloquea seguridad ni activa piezas.
     */
    /** Lista de instalación del gateway VAG leída en el último escaneo (null si no es VAG o no respondió). */
    var lastGateway: GatewayList? = null
        private set

    suspend fun scanModules(
        ids: List<Int> = DEFAULT_SCAN_IDS,
        vag: Boolean = false,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): List<EcuModule> {
        val found = mutableListOf<EcuModule>()
        lastGateway = null
        try {
            for (cmd in listOf("ATH0", "ATAT0", "ATST 19", "ATFCSD 300000", "ATFCSM 1")) runCatching { transport.send(cmd, 1_000) }
            var scanIds = ids
            if (vag) {
                // Grupo VW: el gateway sabe qué módulos tiene el auto; si lo dice, se pregunta solo a esos (mucho más rápido)
                lastGateway = readVagGateway()
                val listed = lastGateway?.let { g -> (g.present + g.coded).mapNotNull { Vag.requestFor(it) } }
                scanIds = if (listed != null && listed.size >= 3) (listed + listOf(0x7E0, 0x7E1)).distinct().sorted() else Vag.SCAN_IDS
            }
            val ids = scanIds
            ids.forEachIndexed { i, req ->
                onProgress(i, ids.size)
                val resp = if (vag) Vag.responseFor(req) else req + 8
                target(req, resp)
                val probe = runCatching { transport.send("3E00", 600) }.getOrDefault("")
                val pb = ElmParser.allBytes(probe)
                val alive = Uds.positive(pb, 0x3E) || Uds.negative(pb, 0x3E) != null
                if (!alive) return@forEachIndexed
                runCatching { transport.send("ATST 64", 800) }      // las respuestas largas necesitan más tiempo
                found += readModule(req, resp)
                runCatching { transport.send("ATST 19", 800) }
            }
            onProgress(ids.size, ids.size)
        } finally {
            restoreObd()
        }
        return found
    }

    /** Lee las tablas de la lista de instalación del gateway VAG (0x710 → 0x77A). Solo lectura (servicio 22). */
    private suspend fun readVagGateway(): GatewayList? {
        target(Vag.GATEWAY_REQ, Vag.responseFor(Vag.GATEWAY_REQ))
        runCatching { transport.send("ATST 64", 800) }
        val present = Vag.parseNodeTable(ElmParser.allBytes(sendPatient("22%04X".format(Vag.DID_PRESENT), 0x22)), Vag.DID_PRESENT)
        val result = if (present == null) null else GatewayList(
            present = present,
            coded = Vag.parseNodeTable(ElmParser.allBytes(sendPatient("22%04X".format(Vag.DID_CODED), 0x22)), Vag.DID_CODED).orEmpty(),
            faults = Vag.parseNodeTable(ElmParser.allBytes(sendPatient("22%04X".format(Vag.DID_FAULTS), 0x22)), Vag.DID_FAULTS).orEmpty(),
        )
        runCatching { transport.send("ATST 19", 800) }
        return result
    }

    private suspend fun target(req: Int, resp: Int) {
        runCatching { transport.send("ATSH %03X".format(req), 800) }
        runCatching { transport.send("ATCRA %03X".format(resp), 800) }
        runCatching { transport.send("ATFCSH %03X".format(req), 800) }
    }

    private suspend fun readModule(req: Int, resp: Int): EcuModule {
        val supplier = readDid(0xF18A)
        val name = readDid(0xF197)
        val part = readDid(0xF187) ?: readDid(0xF191)
        val sw = readDid(0xF195) ?: readDid(0xF189)
        val serial = readDid(0xF18C)
        val vin = Uds.parseModuleVin(ElmParser.allBytes(runCatching { transport.send("22F190", 1_500) }.getOrDefault("")))
        var protocol = "UDS"
        var dtcs: List<ModuleDtc>? = null
        var note = ""
        val raw = sendPatient("1902FF", 0x19)
        val b = ElmParser.allBytes(raw)
        if (Uds.positive(b, 0x19)) {
            // historia solo de los primeros 6 códigos vigentes, para no alargar demasiado el escaneo
            var asked = 0
            dtcs = Uds.parseUdsDtcs(b).map { d ->
                val vigente = d.confirmed || d.pending || d.failingNow || d.failedThisCycle
                if (vigente && asked < 6) { asked++; d.copy(history = readHistory(d)) } else d
            }
        } else {
            // Módulos antiguos hablan KWP2000 (ReadDTCByStatus): se prueban las dos variantes más comunes, solo lectura
            var kb = IntArray(0)
            for (cmd in listOf("1802FF00", "1800FF00")) {
                kb = ElmParser.allBytes(sendPatient(cmd, 0x18))
                if (Uds.positive(kb, 0x18)) { protocol = "KWP2000"; dtcs = Uds.parseKwpDtcs(kb); break }
            }
            if (dtcs == null && (req == 0x7E0 || req == 0x7E1 || req == 0x7E2)) {
                // Motor y caja también contestan el diagnóstico OBD2 estándar (modos 03 y 07) pedido directo a ellos
                val stored = runCatching { ElmParser.parseDtcs(transport.send("03", 4_000), 3, true) }.getOrNull()
                val pending = runCatching { ElmParser.parseDtcs(transport.send("07", 4_000), 7, true) }.getOrNull()
                if (stored != null || pending != null) {
                    protocol = "OBD2"
                    dtcs = (stored.orEmpty().map { ModuleDtc(it, 0, 0x08) } + pending.orEmpty().filter { it !in stored.orEmpty() }.map { ModuleDtc(it, 0, 0x04) })
                }
            }
            if (dtcs == null) note = Uds.nrcText(Uds.negative(b, 0x19) ?: Uds.negative(kb, 0x18))
        }
        return EcuModule(req, resp, name, part, sw, protocol, dtcs, note, vin = vin, supplier = supplier, serial = serial)
    }

    /**
     * Historia de un código (solo lectura, servicio 19): contadores 01 y 02 de los datos extendidos (19 06)
     * y la "foto" del momento en que apareció (19 04). Si el módulo no los entrega, queda en null.
     */
    private suspend fun readHistory(d: ModuleDtc): DtcHistory? {
        val dtc = Uds.dtcBytes(d) ?: return null
        val code = "%02X%02X%02X".format(dtc[0], dtc[1], dtc[2])
        val occ = Uds.parseExtendedRecord(ElmParser.allBytes(sendPatient("1906${code}01", 0x19)), dtc, 0x01)
        val aging = if (occ != null) Uds.parseExtendedRecord(ElmParser.allBytes(sendPatient("1906${code}02", 0x19)), dtc, 0x02) else null
        val snap = Uds.parseSnapshot(ElmParser.allBytes(sendPatient("1904${code}FF", 0x19)), dtc)
        return DtcHistory(occ, aging, snap).takeIf { !it.isEmpty }
    }

    private suspend fun readDid(did: Int): String? {
        val raw = runCatching { transport.send("22%04X".format(did), 1_500) }.getOrDefault("")
        return Uds.parseDidAscii(ElmParser.allBytes(raw), did)
    }

    /** Algunos módulos contestan "espera" (7F xx 78) antes de la respuesta real. */
    private suspend fun sendPatient(cmd: String, sid: Int): String {
        var raw = runCatching { transport.send(cmd, 3_000) }.getOrDefault("")
        repeat(3) {
            val b = ElmParser.allBytes(raw)
            if (Uds.negative(b, sid) == 0x78 && !Uds.positive(b, sid)) {
                raw += runCatching { transport.send("", 3_000) }.getOrDefault("")   // retorno vacío = seguir escuchando
            } else return raw
        }
        return raw
    }

    /** Borra los códigos de un módulo (UDS 14 FFFFFF; KWP 14 FF00). Solo cuando la persona lo confirma. */
    suspend fun clearModuleCodes(m: EcuModule): Boolean {
        try {
            for (cmd in listOf("ATH0", "ATST 64", "ATFCSD 300000", "ATFCSM 1")) runCatching { transport.send(cmd, 1_000) }
            target(m.requestId, m.responseId)
            val raw = if (m.protocol == "KWP2000") sendPatient("14FF00", 0x14) else sendPatient("14FFFFFF", 0x14)
            return Uds.positive(ElmParser.allBytes(raw), 0x14)
        } finally {
            restoreObd()
        }
    }

    /** Relee solo los códigos de un módulo (tras borrarlos o para refrescar). */
    suspend fun rereadModule(m: EcuModule): EcuModule {
        try {
            for (cmd in listOf("ATH0", "ATST 64", "ATFCSD 300000", "ATFCSM 1")) runCatching { transport.send(cmd, 1_000) }
            target(m.requestId, m.responseId)
            return readModule(m.requestId, m.responseId).let { fresh ->
                fresh.copy(
                    name = fresh.name ?: m.name, partNumber = fresh.partNumber ?: m.partNumber, software = fresh.software ?: m.software,
                    vin = fresh.vin ?: m.vin, supplier = fresh.supplier ?: m.supplier, serial = fresh.serial ?: m.serial,
                )
            }
        } finally {
            restoreObd()
        }
    }

    /**
     * Busca el kilometraje en todos los lugares que conocemos, solo con lectura:
     * 1) PID A6 del modo 01 (estándar desde 2019, pocos autos); 2) el mismo dato por UDS (DID F4A6) en el motor;
     * 3) Ford/Mazda: DID DD01 en el motor, el tablero (720) y la carrocería (726).
     */
    suspend fun readOdometer(supported: Set<Int>, make: String): OdometerReading? {
        if (0xA6 in supported) {
            runCatching { readSensor(Sensor.ODOMETER) }.getOrNull()?.takeIf { it > 0 }?.let {
                return OdometerReading(it.toInt(), "Computador del motor (OBD estándar)")
            }
        }
        if (!canScanModules) return null
        val m = make.uppercase()
        val tries = buildList {
            add(Triple(0x7E0, 0xF4A6, "Computador del motor (UDS)"))
            if ("FORD" in m || "MAZDA" in m) {
                add(Triple(0x720, 0xDD01, "Tablero (Ford/Mazda)"))
                add(Triple(0x726, 0xDD01, "Módulo de carrocería (Ford/Mazda)"))
                add(Triple(0x7E0, 0xDD01, "Computador del motor (Ford/Mazda)"))
            }
        }
        try {
            for (cmd in listOf("ATH0", "ATAT0", "ATST 64", "ATFCSD 300000", "ATFCSM 1")) runCatching { transport.send(cmd, 1_000) }
            for ((req, did, source) in tries) {
                target(req, req + 8)
                val raw = sendPatient("22%04X".format(did), 0x22)
                Uds.parseOdometer(ElmParser.allBytes(raw), did)?.let { return OdometerReading(it, source) }
            }
        } finally {
            restoreObd()
        }
        return null
    }

    /**
     * Lee datos propios de la marca (servicios 21/22, solo lectura). Agrupa por computador para cambiar de
     * dirección lo menos posible. Con [probe], si un computador no contesta nada al primer pedido se salta
     * el resto de sus pedidos, para no esperar en vano a módulos que el auto no tiene.
     * Devuelve, por cada comando que respondió, sus valores decodificados.
     */
    suspend fun readBrand(cmds: List<cl.faro.brand.BrandCommand>, probe: Boolean = false): Map<cl.faro.brand.BrandCommand, Map<String, Double>> {
        val out = linkedMapOf<cl.faro.brand.BrandCommand, Map<String, Double>>()
        if (cmds.isEmpty()) return out
        try {
            for (cmd in listOf("ATH0", "ATAT0", "ATST 64", "ATFCSD 300000", "ATFCSM 1")) runCatching { transport.send(cmd, 1_000) }
            for ((hdr, group) in cmds.groupBy { it.header to (it.responseId ?: (it.header + 8)) }) {
                target(hdr.first, hdr.second)
                for ((i, c) in group.withIndex()) {
                    val bytes = ElmParser.allBytes(sendPatient(c.request, c.service))
                    // al explorar: si el computador no contesta nada al primer pedido, el auto no lo tiene
                    if (probe && i == 0 && bytes.isEmpty()) break
                    val values = c.decode(bytes)
                    if (values.isNotEmpty()) out[c] = values
                }
            }
        } finally {
            restoreObd()
        }
        return out
    }

    /** Vuelve al modo OBD normal (pedidos funcionales a 7DF, filtros automáticos). */
    private suspend fun restoreObd() {
        for (cmd in listOf("ATFCSM 0", "ATCRA", "ATSH 7DF", "ATST 32", "ATAT1")) runCatching { transport.send(cmd, 1_000) }
    }

    /** PIDs del modo 01 que la ECU declara soportar. */
    suspend fun supportedPids(): Set<Int> {
        val result = mutableSetOf<Int>()
        var base = 0x00
        while (base <= 0xC0) {
            val raw = transport.send("01%02X".format(base), 3_000)
            val data = ElmParser.parseMode01(raw, base, 4) ?: break
            result += ElmParser.decodeSupportMask(base, data)
            if ((base + 0x20) !in result) break
            base += 0x20
        }
        return result
    }

    suspend fun readSensor(sensor: Sensor): Double? {
        if (sensor == Sensor.BATTERY_VOLTAGE) return readAdapterVoltage()
        val raw = transport.send("01%02X".format(sensor.pid), 1_500)
        val data = ElmParser.parseMode01(raw, sensor.pid, sensor.bytes) ?: return null
        return sensor.decode(data)
    }

    suspend fun readAdapterVoltage(): Double? = ElmParser.parseVoltage(transport.send("ATRV", 1_500))

    suspend fun readVin(): String? = ElmParser.parseVin(transport.send("0902", 4_000))

    /**
     * VIN por UDS (22 F190), para autos que no lo entregan por el modo 09 (muchos VW/Audi y autos nuevos).
     * Prueba el motor, la caja y el gateway del grupo VW. Solo lectura.
     */
    suspend fun readVinUds(): String? {
        if (!isCan) return null
        return try {
            for (cmd in listOf("ATH0", "ATAT0", "ATST 32", "ATFCSD 300000", "ATFCSM 1")) runCatching { transport.send(cmd, 1_000) }
            listOf(0x7E0 to 0x7E8, 0x7E1 to 0x7E9, Vag.GATEWAY_REQ to Vag.responseFor(Vag.GATEWAY_REQ)).firstNotNullOfOrNull { (req, resp) ->
                target(req, resp)
                Uds.parseModuleVin(ElmParser.allBytes(sendPatient("22F190", 0x22)))?.takeIf { it.length == 17 }
            }
        } finally {
            restoreObd()
        }
    }

    suspend fun readStoredDtcs(): List<String> = ElmParser.parseDtcs(transport.send("03", 4_000), 3, isCan)

    suspend fun readPendingDtcs(): List<String> = ElmParser.parseDtcs(transport.send("07", 4_000), 7, isCan)

    /** Modo 0A: códigos permanentes (CAN, 2010+ aprox.). Vacío si el auto no lo soporta. */
    suspend fun readPermanentDtcs(): List<String> =
        if (isCan) ElmParser.parseDtcs(transport.send("0A", 4_000), 0x0A, isCan) else emptyList()

    /** Modo 09: software de la ECU (CALID), su huella (CVN) y el nombre del módulo. */
    suspend fun readEcuInfo(): EcuInfo? {
        if (!isCan) return null
        val cal = runCatching { Mode09.parseAscii(transport.send("0904", 4_000), 0x04, 16) }.getOrDefault(emptyList())
        val cvn = runCatching { Mode09.parseCvn(transport.send("0906", 4_000)) }.getOrDefault(emptyList())
        val name = runCatching { Mode09.parseAscii(transport.send("090A", 4_000), 0x0A, 20) }.getOrDefault(emptyList())
        return if (cal.isEmpty() && cvn.isEmpty() && name.isEmpty()) null else EcuInfo(cal, cvn, name)
    }

    /** Modo 06: resultados de los autodiagnósticos del auto. Solo CAN. */
    suspend fun readTestResults(): List<TestResult>? {
        if (!isCan) return null
        val mids = mutableSetOf<Int>()
        var base = 0x00
        while (base <= 0xE0) {
            val support = Mode06.parseSupport(transport.send("06%02X".format(base), 3_000), base) ?: break
            mids += support
            if ((base + 0x20) !in support) break
            base += 0x20
        }
        if (mids.isEmpty()) return null
        return mids.filter { it % 0x20 != 0 }.sorted().flatMap { mid ->
            runCatching { Mode06.parse(transport.send("06%02X".format(mid), 3_000)) }.getOrDefault(emptyList())
        }
    }

    suspend fun readMonitorStatus(): MonitorStatus? =
        ElmParser.parseMode01(transport.send("0101", 1_500), 0x01, 4)?.let { ElmParser.decodeMonitorStatus(it) }
}

/** Funciones puras de parseo (testeables sin hardware). */
object ElmParser {

    private val framePrefix = Regex("^[0-9A-F]{1,2}:\\s*")

    fun cleanLines(raw: String): List<String> =
        raw.split('\r', '\n')
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() && it != ">" && !it.startsWith("SEARCHING") && !it.startsWith("BUS INIT") }

    /** Convierte una línea de respuesta en bytes; null si no es una línea de datos. */
    fun lineToBytes(line: String): IntArray? {
        val hex = line.trim().uppercase().replace(framePrefix, "").replace(" ", "")
        if (hex.isEmpty() || hex.length % 2 != 0) return null
        if (!hex.all { it in '0'..'9' || it in 'A'..'F' }) return null
        return IntArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16) }
    }

    /** Todos los bytes de datos de una respuesta (multi-trama incluida), en orden. */
    fun allBytes(raw: String): IntArray {
        // En respuestas largas (multi-trama) el ELM muestra primero el largo total ("01A") y luego "0: …", "1: …".
        // La última trama viene rellena (AA, 55, 00…): se recorta al largo declarado para no leer basura como códigos.
        val out = ArrayList<Int>()
        var segStart = -1
        var segLen = 0
        fun close() {
            if (segStart >= 0) {
                while (out.size > segStart + segLen) out.removeAt(out.size - 1)
                segStart = -1
            }
        }
        for (line in cleanLines(raw)) {
            val compact = line.replace(" ", "")
            if (compact.length == 3 && compact.all { it in '0'..'9' || it in 'A'..'F' }) {
                close(); segStart = out.size; segLen = compact.toInt(16); continue
            }
            if (!framePrefix.containsMatchIn(line)) close()
            lineToBytes(line)?.let { b -> b.forEach { out.add(it) } }
        }
        close()
        return out.toIntArray()
    }

    /**
     * Respuesta a un pedido de varios PIDs (p.ej. "010C0D05"): 41 0C a b 0D a 05 a …
     * [lengths] = bytes de datos de cada PID pedido. Si aparece un PID desconocido se detiene (no se puede seguir alineado).
     */
    fun parseMultiPid(raw: String, lengths: Map<Int, Int>): Map<Int, IntArray> {
        val out = linkedMapOf<Int, IntArray>()
        val b = allBytes(raw)
        var i = 0
        while (i < b.size) {
            if (b[i] != 0x41) { i++; continue }
            var j = i + 1
            while (j < b.size) {
                val n = lengths[b[j]] ?: break
                if (j + 1 + n > b.size) break
                out.putIfAbsent(b[j], b.copyOfRange(j + 1, j + 1 + n))
                j += 1 + n
            }
            i = maxOf(j, i + 1)
        }
        return out
    }

    fun parseMode01(raw: String, pid: Int, nBytes: Int): IntArray? {
        for (line in cleanLines(raw)) {
            val b = lineToBytes(line) ?: continue
            for (i in 0 until b.size - 1) {
                if (b[i] == 0x41 && b[i + 1] == pid && i + 2 + nBytes <= b.size) {
                    return b.copyOfRange(i + 2, i + 2 + nBytes)
                }
            }
        }
        return null
    }

    fun decodeSupportMask(base: Int, data: IntArray): Set<Int> {
        val out = mutableSetOf<Int>()
        for (byteIdx in 0 until 4) for (bit in 0 until 8) {
            if ((data[byteIdx] shr (7 - bit)) and 1 == 1) out += base + byteIdx * 8 + bit + 1
        }
        return out
    }

    fun parseVoltage(raw: String): Double? =
        Regex("(\\d{1,2}\\.\\d)").find(raw)?.groupValues?.get(1)?.toDoubleOrNull()

    fun parseVin(raw: String): String? {
        val lines = cleanLines(raw).mapNotNull { lineToBytes(it) }
        if (lines.isEmpty()) return null
        val bytes = mutableListOf<Int>()
        val perLineHeader = lines.size > 1 && lines.all { it.size >= 3 && it[0] == 0x49 && it[1] == 0x02 }
        if (perLineHeader) {
            lines.forEach { bytes.addAll(it.drop(3)) }        // protocolos no-CAN
        } else {
            val all = lines.flatMap { it.toList() }           // CAN multi-frame
            val idx = (0 until all.size - 1).firstOrNull { all[it] == 0x49 && all[it + 1] == 0x02 } ?: return null
            bytes.addAll(all.drop(idx + 3))
        }
        val vin = bytes.filter { it in 0x30..0x5A }.map { it.toChar() }.filter { it.isLetterOrDigit() }.joinToString("")
        return if (vin.length >= 17) vin.takeLast(17) else null
    }

    fun parseDtcs(raw: String, mode: Int, isCan: Boolean): List<String> {
        val header = 0x40 + mode
        val lines = cleanLines(raw).mapNotNull { lineToBytes(it) }
        val codes = mutableListOf<String>()
        if (isCan) {
            val all = lines.flatMap { it.toList() }
            var i = 0
            while (i < all.size) {
                if (all[i] == header && i + 1 < all.size) {
                    val count = all[i + 1]
                    var j = i + 2
                    repeat(count) {
                        if (j + 1 < all.size) decodeDtc(all[j], all[j + 1])?.let(codes::add)
                        j += 2
                    }
                    i = j
                } else i++
            }
        } else {
            for (b in lines) {
                if (b.isEmpty() || b[0] != header) continue
                var j = 1
                while (j + 1 < b.size) {
                    decodeDtc(b[j], b[j + 1])?.let(codes::add)
                    j += 2
                }
            }
        }
        return codes.distinct()
    }

    fun decodeDtc(a: Int, b: Int): String? {
        if (a == 0 && b == 0) return null
        val letter = "PCBU"[(a shr 6) and 3]
        return "%c%d%X%02X".format(letter, (a shr 4) and 3, a and 0xF, b)
    }

    fun decodeMonitorStatus(b: IntArray): MonitorStatus {
        var available = 0
        var incomplete = 0
        for (k in 0..2) if ((b[1] and (1 shl k)) != 0) {
            available++
            if ((b[1] and (1 shl (k + 4))) != 0) incomplete++
        }
        for (k in 0..7) if ((b[2] and (1 shl k)) != 0) {
            available++
            if ((b[3] and (1 shl k)) != 0) incomplete++
        }
        return MonitorStatus(
            milOn = (b[0] and 0x80) != 0,
            dtcCount = b[0] and 0x7F,
            monitorsAvailable = available,
            monitorsIncomplete = incomplete,
            compressionIgnition = (b[1] and 0x08) != 0,
        )
    }
}
