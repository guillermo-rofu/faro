package cl.faro.monitor

import android.content.Context
import cl.faro.BuildConfig
import cl.faro.cloud.CloudClient
import cl.faro.data.AppSettings
import cl.faro.data.CarRecord
import cl.faro.data.Garage
import cl.faro.diagnosis.GuidedTest
import cl.faro.diagnosis.GuidedTests
import cl.faro.diagnosis.TestVerdict
import cl.faro.obd.Coverage
import cl.faro.obd.EcuInfo
import cl.faro.obd.TestResult
import cl.faro.data.HealthRecord
import cl.faro.data.Store
import cl.faro.diagnosis.AnalysisInput
import cl.faro.diagnosis.AnalysisResult
import cl.faro.diagnosis.DiagnosisEngine
import cl.faro.diagnosis.MarketPrice
import cl.faro.diagnosis.PriceSource
import cl.faro.diagnosis.Sample
import cl.faro.diagnosis.Severity
import cl.faro.obd.Elm327
import cl.faro.obd.MonitorStatus
import cl.faro.obd.ObdException
import cl.faro.obd.ObdTimeoutException
import cl.faro.obd.ObdTransport
import cl.faro.obd.Sensor
import cl.faro.purchase.ForecastEngine
import cl.faro.purchase.ForecastInput
import cl.faro.purchase.ForecastResult
import cl.faro.purchase.MileageCheck
import cl.faro.purchase.MileageReport
import cl.faro.vehicle.RangeProfile
import cl.faro.vehicle.RangeProfileFactory
import cl.faro.vehicle.VehicleProfile
import cl.faro.vehicle.VinDecoder
import cl.faro.vehicle.VinLookup
import cl.faro.vehicle.CatalogCandidate
import cl.faro.vehicle.FamilyCatalog
import cl.faro.vehicle.OcrLine
import cl.faro.vehicle.PadronData
import cl.faro.vehicle.PadronParser
import cl.faro.vehicle.VinCheck
import cl.faro.vehicle.VoteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Calendar

enum class Phase { IDLE, CONNECTING, MONITORING, ERROR }

enum class StepStatus { PENDING, ACTIVE, DONE, SKIPPED }

/** Un paso de la revisión, contado en simple ("Buscando avisos de falla…") con su resultado. */
data class ScanStep(val id: String, val label: String, val status: StepStatus = StepStatus.PENDING, val detail: String = "")

object ScanSteps {
    fun initial() = listOf(
        ScanStep("connect", "Conectando con tu escáner"),
        ScanStep("adapter", "Conociendo tu escáner"),
        ScanStep("sensors", "Viendo qué sensores tiene tu auto"),
        ScanStep("vin", "Leyendo la identidad del auto"),
        ScanStep("codes", "Buscando avisos de falla en el motor"),
        ScanStep("km", "Buscando el kilometraje"),
        ScanStep("live", "Midiendo el motor en vivo"),
    )
}

/** Flujo "foto del padrón": lectura → versiones del catálogo → elección → voto. */
data class PadronState(
    val reading: Boolean = false,
    val data: PadronData? = null,
    val vinCheck: VinCheck = VinCheck.NONE,
    val searching: Boolean = false,
    val candidates: List<CatalogCandidate> = emptyList(),
    val preselected: Int? = null,
    val offline: Boolean = false,          // sin internet: solo la lista local de modelos (no se vota)
    val message: String = "",
    val done: Boolean = false,
    val vote: VoteResult? = null,
)

/** Una solicitud de cotización con su último estado conocido. */
data class QuoteRequestView(
    val record: cl.faro.data.QuoteRequestRecord,
    val status: cl.faro.diagnosis.RequestStatus? = null,
    val loading: Boolean = false,
    val message: String = "",
)

/** Prueba guiada en curso o terminada. */
data class GuidedRun(
    val test: GuidedTest,
    val startedAt: Long,
    val elapsedS: Int = 0,
    val verdict: TestVerdict? = null,
) {
    val running: Boolean get() = verdict == null
}

data class UiState(
    val phase: Phase = Phase.IDLE,
    val message: String = "Sin conexión",
    val source: String = "",
    val simulated: Boolean = false,
    val live: Map<Sensor, Double> = emptyMap(),
    val supported: List<Sensor> = emptyList(),
    val trends: Map<Sensor, List<Double>> = emptyMap(),
    val vin: String? = null,
    val protocol: String = "",
    val storedDtcs: List<String> = emptyList(),
    val pendingDtcs: List<String> = emptyList(),
    val monitor: MonitorStatus? = null,
    val analysis: AnalysisResult? = null,
    val profile: VehicleProfile = VehicleProfile(),
    val ranges: RangeProfile = RangeProfileFactory.build(VehicleProfile()),
    val history: List<HealthRecord> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val cloudEnabled: Boolean = false,
    val prices: Map<String, MarketPrice> = emptyMap(),
    val forecast: ForecastResult? = null,
    val forecastLoading: Boolean = false,
    val vinLookup: VinLookup? = null,
    val vinLookupLoading: Boolean = false,
    val vinLookupMessage: String = "",
    val padron: PadronState = PadronState(),
    // Garaje
    val cars: List<CarRecord> = emptyList(),
    val activeCarId: String = "",
    /** El auto no entregó su VIN: hay que preguntar cuál es (para no usar la ficha de otro). */
    val askWhichCar: Boolean = false,
    // Lectura ampliada
    val supportedPids: Set<Int> = emptySet(),
    val permanentDtcs: List<String> = emptyList(),
    val ecuInfo: EcuInfo? = null,
    // Pruebas
    val selfTests: List<TestResult>? = null,
    val selfTestsLoading: Boolean = false,
    val selfTestsMessage: String = "",
    val guided: GuidedRun? = null,
    /** Resultados de las pruebas guiadas hechas en esta sesión (el experto los considera). */
    val guidedResults: Map<String, TestVerdict> = emptyMap(),
    // Mecánico experto (IA)
    val expert: cl.faro.diagnosis.ExpertOpinion? = null,
    val expertLoading: Boolean = false,
    val expertMessage: String = "",
    // Adaptador y módulos
    val adapterName: String = "",
    val adapterFast: Boolean = false,              // OBDLink (STN): lectura de varios sensores por pedido
    val readsPerSecond: Int = 0,
    val canScanModules: Boolean = false,
    val modules: List<cl.faro.obd.EcuModule>? = null,
    val moduleScanDone: Int = 0,
    val moduleScanTotal: Int = 0,
    val moduleScanning: Boolean = false,
    val modulesMessage: String = "",
    val evapSupported: Boolean? = null,
    val evapMessage: String = "",
    /** Kilometraje encontrado en el auto (OBD estándar, UDS o módulo de la marca). */
    val odometer: cl.faro.obd.OdometerReading? = null,
    /** Síntomas que marcó el dueño: enfocan la lectura y se cruzan con el diagnóstico. */
    val symptoms: Set<String> = emptySet(),
    /** Datos propios de la marca (hoy Mitsubishi, desde OBDb). null = aún no se exploran o no aplica. */
    val brand: cl.faro.brand.BrandState? = null,
    /** Lista de instalación del gateway (autos del grupo VW), del último escaneo de módulos. */
    val gateway: cl.faro.obd.GatewayList? = null,
    /** Lo que el dueño escribió y lo que Faro entendió (IA o palabras clave). */
    val symptomsText: String = "",
    val triage: cl.faro.diagnosis.SymptomTriage? = null,
    val triageLoading: Boolean = false,
    /** Pasos de la conexión, contados en simple mientras Faro revisa el auto. */
    val scanSteps: List<ScanStep> = emptyList(),
    // Cotizaciones de talleres
    val quoteRequests: List<QuoteRequestView> = emptyList(),
    val quoteSending: Boolean = false,
    val quoteMessage: String = "",
) {
    /** Solicitudes del auto activo, la más nueva primero. */
    val activeQuotes: List<QuoteRequestView> get() = quoteRequests.filter { it.record.carId == activeCarId }.sortedByDescending { it.record.createdAt }

    val coverage: Coverage get() = Coverage.of(supportedPids)
    val activeCar: CarRecord? get() = cars.firstOrNull { it.id == activeCarId }

    /** Kilometraje: computador del motor (PID A6) si existe; si no, el del tablero ingresado por el usuario. */
    fun mileage(currentYear: Int): MileageReport {
        val odo = odometer ?: live[Sensor.ODOMETER]?.let { cl.faro.obd.OdometerReading(it.toInt(), "Computador del motor (OBD estándar)") }
        return MileageCheck.evaluate(odo?.km?.toDouble(), settings.dashboardKm, profile.year, currentYear, odo?.source ?: "Computador del motor")
    }
}

/**
 * Orquesta la sesión de monitoreo: conecta, lee sensores en ciclo, ejecuta el diagnóstico local
 * y expone todo como [StateFlow] para la UI y el servicio en primer plano.
 */
object MonitorManager {

    private const val MAX_SAMPLES = 1_800      // ~30 min de historial en memoria
    private const val TREND_POINTS = 60
    private const val HISTORY_INTERVAL_MS = 60_000L

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var store: Store? = null
    private val samples = ArrayDeque<Sample>()
    private var lastHistorySave = 0L
    /** Inicio de la sesión actual (para reemplazar su registro en vez de sumar uno por minuto). */
    @Volatile private var sessionStart = 0L
    /** Huella del auto conectado en esta sesión. */
    @Volatile private var sessionFingerprint = ""
    private val cloud = CloudClient(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY)
    private val requestedPrices = mutableSetOf<String>()
    @Volatile private var families = FamilyCatalog(emptyList())
    private var garage = Garage()
    /** Pedidos puntuales (modo 06, etc.) que se atienden entre ciclos de lectura, sin chocar con el monitoreo. */
    private val requests = Channel<suspend (Elm327) -> Unit>(Channel.UNLIMITED)
    private val guidedSamples = mutableListOf<Sample>()

    val isActive: Boolean get() = job?.isActive == true

    fun init(context: Context) {
        if (store != null) return
        val s = Store(context.applicationContext)
        store = s
        garage = s.loadGarage()
        val car = garage.active ?: CarRecord(Store.newCarId()).also { garage = garage.upsert(it).copy(activeId = it.id) }
        garage = garage.copy(activeId = car.id)
        val p = car.profile
        _state.update {
            it.copy(
                profile = p, ranges = RangeProfileFactory.build(p), history = car.history,
                settings = withCarSettings(s.loadSettings(), car), cloudEnabled = cloud.enabled,
                cars = garage.cars, activeCarId = car.id,
                quoteRequests = s.loadRequests().map { r -> QuoteRequestView(r) },
            )
        }
        // La lista de modelos se carga después de poner el perfil guardado en pantalla (antes podía perderse la carrocería)
        val assets = context.applicationContext.assets
        scope.launch(Dispatchers.IO) {
            families = runCatching { FamilyCatalog.parse(assets.open("catalogo_familias.json").bufferedReader().use { it.readText() }) }
                .getOrDefault(FamilyCatalog(emptyList()))
            val cur = _state.value.profile
            if (cur.bodyStyle.isBlank()) withBodyStyle(cur).takeIf { it != cur }?.let { setProfile(it, persist = !_state.value.simulated) }
        }
    }

    fun start(transport: ObdTransport) {
        job?.cancel()
        cl.faro.obd.TechLog.reset("Faro ${cl.faro.BuildConfig.VERSION_NAME} · ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}")
        job = scope.launch { runSession(cl.faro.obd.LoggingTransport(transport)) }
    }

    fun stop() {
        job?.cancel()
        job = null
        _state.update { it.copy(phase = Phase.IDLE, message = "Desconectado") }
    }

    /** Cambios hechos por el usuario en la ficha del vehículo (cilindrada, combustible, etc.). */
    fun updateProfile(p: VehicleProfile) {
        val old = _state.value.profile
        // si el usuario cambió marca o modelo a mano, la carrocería y la versión del catálogo dejan de valer
        val changed = !old.make.equals(p.make, true) || !old.model.equals(p.model, true)
        val fixed = if (changed) p.copy(bodyStyle = "", catalogoId = 0, identifiedBy = "manual") else p
        setProfile(fixed.copy(userConfirmed = true))
        scope.launch { analyze() }
    }

    fun clearHistory() {
        _state.update { it.copy(history = emptyList()) }
        persistActive { it.copy(history = emptyList()) }
    }

    /** Carrocería para la ilustración desde la lista local de modelos, si aún no la tenemos. */
    private fun withBodyStyle(p: VehicleProfile): VehicleProfile {
        if (p.bodyStyle.isNotBlank() || p.model.isBlank()) return p
        val b = families.bodyStyleFor(p.make, p.model, p.year.takeIf { it > 0 }) ?: return p
        return p.copy(bodyStyle = b.code)
    }

    /** persist = false: solo en pantalla (simulador); el auto real guardado no se toca. */
    private fun setProfile(input: VehicleProfile, persist: Boolean = true) {
        val p = withBodyStyle(input)
        if (persist) persistActive { it.copy(profile = p) }
        val old = _state.value.profile
        val sameCar = old.make == p.make && old.model == p.model && old.year == p.year && old.tier == p.tier
        if (!sameCar) synchronized(requestedPrices) { requestedPrices.clear() }
        _state.update {
            it.copy(
                profile = p, ranges = RangeProfileFactory.build(p),
                prices = if (sameCar) it.prices else emptyMap(),
                forecast = if (sameCar) it.forecast else null,
            )
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val s = transform(_state.value.settings)
        store?.saveSettings(s)
        _state.update { it.copy(settings = s) }
        // km del tablero y proyección son de cada auto
        persistActive { it.copy(dashboardKm = s.dashboardKm, kmNext6m = s.kmNext6m, hasServiceHistory = s.hasServiceHistory) }
    }

    // ---------------- Garaje ----------------

    private fun withCarSettings(s: AppSettings, c: CarRecord) =
        s.copy(dashboardKm = c.dashboardKm, kmNext6m = c.kmNext6m, hasServiceHistory = c.hasServiceHistory)

    /** El auto real guardado que está activo (durante la demo, en pantalla hay otro). */
    private fun activeRecord(): CarRecord? = synchronized(this) { garage.active }

    private fun persistActive(change: (CarRecord) -> CarRecord) {
        val g = synchronized(this) {
            val cur = garage.active ?: return
            garage = garage.upsert(change(cur))
            garage
        }
        store?.saveGarage(g)
        _state.update { it.copy(cars = g.cars, activeCarId = g.activeId) }
    }

    /** Cambia el auto activo: su ficha, km del tablero e historial. */
    fun switchCar(id: String) {
        val g = synchronized(this) {
            if (garage.cars.none { it.id == id }) return
            garage = garage.copy(activeId = id).let { g ->
                g.upsert(g.cars.first { it.id == id }.copy(lastSeen = System.currentTimeMillis()))
            }
            garage
        }
        store?.saveGarage(g)
        val car = g.active ?: return
        synchronized(requestedPrices) { requestedPrices.clear() }
        _state.update {
            it.copy(
                cars = g.cars, activeCarId = car.id, askWhichCar = false,
                profile = car.profile, ranges = RangeProfileFactory.build(car.profile), history = car.history,
                settings = withCarSettings(it.settings, car), prices = emptyMap(), forecast = null,
                padron = PadronState(), vinLookup = null, vinLookupMessage = "", expert = null, expertMessage = "",
            )
        }
        scope.launch { analyze() }
    }

    /** Agrega un auto vacío y lo deja activo (se completa con el VIN, el padrón o a mano). */
    fun addCar(): String {
        val car = CarRecord(Store.newCarId(), lastSeen = System.currentTimeMillis())
        synchronized(this) { garage = garage.upsert(car) }
        switchCar(car.id)
        return car.id
    }

    fun deleteCar(id: String) {
        val g = synchronized(this) {
            garage = garage.copy(cars = garage.cars.filter { it.id != id })
            if (garage.cars.isEmpty()) garage = Garage(listOf(CarRecord(Store.newCarId())))
            garage
        }
        val next = if (g.activeId == id || g.cars.none { it.id == g.activeId }) g.cars.maxByOrNull { it.lastSeen }!!.id else g.activeId
        synchronized(this) { garage = garage.copy(activeId = next) }
        switchCar(next)
    }

    /** Respuesta a "¿qué auto conectaste?" cuando el auto no entrega VIN. */
    fun answerWhichCar(id: String?) {
        // Faro ya abrió una ficha nueva para este auto: "otro auto" la conserva; elegir uno del garaje la descarta
        val current = activeRecord()
        if (id != null && id != current?.id) {
            switchCar(id)
            if (current != null && current.history.isEmpty() && current.profile.vin.isBlank() && current.profile.model.isBlank()) deleteCar(current.id)
            if (sessionFingerprint.isNotBlank()) persistActive { it.copy(fingerprint = sessionFingerprint) }
        } else if (id == null && current == null) addCar()
        _state.update { it.copy(askWhichCar = false) }
    }

    // ---------------- Foto del padrón: identificación oficial y VIN aprendidos ----------------

    /** VIN real del auto conectado (nunca el del simulador). */
    private fun scannerVin(): String? {
        val st = _state.value
        val vin = if (st.simulated) activeRecord()?.profile?.vin else st.vin ?: st.profile.vin
        return vin?.takeIf { it.length == 17 }
    }

    /** Lee la foto con ML Kit en el teléfono. Corre fuera de la pantalla: no se corta si cambias de pestaña. */
    fun readPadron(context: Context, uri: android.net.Uri, deleteAfter: java.io.File?) {
        if (_state.value.padron.reading) return
        padronReading(true)
        val app = context.applicationContext
        scope.launch {
            try {
                val lines = cl.faro.ocr.PadronOcr.read(app, uri)
                padronReading(false)
                onPadronRead(lines)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                padronReading(false, "No se pudo leer la foto (${e.message ?: "error"}). Intenta de nuevo.")
            } finally {
                deleteAfter?.let { f -> runCatching { f.delete() } }
            }
        }
    }

    fun padronReading(on: Boolean, error: String = "") =
        _state.update { it.copy(padron = it.padron.copy(reading = on, message = error, done = false)) }

    fun resetPadron() = _state.update { it.copy(padron = PadronState()) }

    /** Texto reconocido por el OCR (en el teléfono) → datos del padrón → búsqueda en el catálogo. */
    fun onPadronRead(lines: List<OcrLine>) {
        val raw = PadronParser.parse(lines, currentYear())
        if (!raw.isUseful) {
            _state.update { it.copy(padron = PadronState(message = "No pude leer el padrón. Prueba con buena luz, sin reflejos y con el documento completo en la foto.")) }
            return
        }
        val data = raw.copy(make = families.matchMake(raw.make) ?: raw.make?.let { VinLookup.prettify(it) })
        _state.update { it.copy(padron = PadronState(data = data, vinCheck = PadronParser.compareVin(data.vin, scannerVin()))) }
        searchPadron()
    }

    /** El usuario corrigió a mano lo que leyó el OCR. */
    fun editPadron(make: String, model: String, year: Int?) {
        val cur = _state.value.padron.data ?: PadronData()
        val data = cur.copy(make = families.matchMake(make) ?: make.trim().ifBlank { null }, model = model.trim().ifBlank { null }, year = year)
        _state.update { it.copy(padron = it.padron.copy(data = data, done = false, message = "")) }
        searchPadron()
    }

    private fun searchPadron() {
        val data = _state.value.padron.data ?: return
        val make = data.make.orEmpty()
        val model = data.model.orEmpty()
        val year = data.year ?: (data.vin ?: scannerVin())?.let { VinDecoder.decodeYear(it, currentYear()) }
        _state.update { it.copy(padron = it.padron.copy(searching = true, candidates = emptyList(), preselected = null)) }
        scope.launch(Dispatchers.IO) {
            val remote = if (cloud.enabled && (make.isNotBlank() || model.isNotBlank())) cloud.searchCatalog(make, model, year) else null
            val list = if (!remote.isNullOrEmpty()) remote.take(3) else localCandidates(make, model, year)
            val offline = remote == null && list.isNotEmpty()
            _state.update {
                it.copy(padron = it.padron.copy(
                    searching = false, candidates = list, offline = offline,
                    preselected = CatalogCandidate.clearWinner(list)?.catalogoId,
                    message = when {
                        list.isEmpty() -> "No encontré ese modelo en el catálogo de homologación. Revisa la marca y el modelo."
                        offline && cloud.enabled -> "Sin conexión: usé la lista de modelos del teléfono."
                        remote != null && remote.isEmpty() -> "No encontré la versión exacta en el catálogo; reconocí el modelo con la lista del teléfono."
                        else -> ""
                    },
                ))
            }
        }
    }

    /** Sin internet: la lista local de modelos da familia y carrocería (sin versión exacta, por eso no se vota). */
    private fun localCandidates(make: String, model: String, year: Int?): List<CatalogCandidate> {
        val f = families.matchFamily(make, model, year) ?: return emptyList()
        return listOf(CatalogCandidate(0, f.make, f.name, model.ifBlank { f.name }, f.body?.code, null, null, null, null, null, 1.0))
    }

    /** El usuario eligió su versión: se aplica al perfil y, si el VIN es confiable, se registra el voto. */
    fun confirmPadron(c: CatalogCandidate) {
        val ps = _state.value.padron
        val data = ps.data ?: PadronData()
        val scanner = scannerVin()
        val vin = when (ps.vinCheck) {
            VinCheck.MATCH, VinCheck.OCR_TYPO, VinCheck.ONLY_SCANNER -> scanner
            VinCheck.ONLY_PADRON -> data.vin
            VinCheck.MISMATCH, VinCheck.NONE -> null
        }
        val year = data.year ?: vin?.let { VinDecoder.decodeYear(it, currentYear()) }
        // durante la demo en pantalla está el auto de ejemplo: el padrón se aplica a tu auto guardado
        val base = if (_state.value.simulated) activeRecord()?.profile ?: _state.value.profile else _state.value.profile
        setProfile(c.applyTo(base, year, vin ?: base.vin.takeIf { it.isNotBlank() }))
        scope.launch { analyze() }

        val pattern = vin?.take(11)
        val canVote = c.catalogoId > 0 && pattern != null && cloud.enabled && pattern !in _state.value.settings.votedPatterns
        _state.update {
            it.copy(padron = it.padron.copy(done = true, message = when {
                ps.vinCheck == VinCheck.MISMATCH -> "Ojo: el VIN del padrón no coincide con el del auto conectado. Guardé los datos, pero no los usé para identificar otros autos."
                canVote -> "Listo. Registrando tu padrón…"
                else -> "Listo. Datos del padrón guardados."
            }))
        }
        if (!canVote) return
        scope.launch(Dispatchers.IO) {
            val vote = cloud.confirmVehicle(vin!!, c.catalogoId, year, voterId())
            if (vote != null) updateSettings { s -> s.copy(votedPatterns = (s.votedPatterns + pattern!!).takeLast(50)) }
            _state.update {
                it.copy(padron = it.padron.copy(vote = vote, message = when {
                    vote == null -> "Datos guardados. No se pudo registrar el padrón en Faro (sin conexión); no afecta a tu auto."
                    vote.confirmed -> "¡Gracias! Con tu padrón, Faro ya reconoce automáticamente los ${c.model} con este VIN."
                    else -> "¡Gracias! Tu padrón es el primer voto para reconocer los ${c.model} con este VIN. Con uno más quedará confirmado."
                }))
            }
            lookupVin(vin!!, refresh = true)   // completa motor y distribución sin pisar lo confirmado
        }
    }

    /** Identificador anónimo de esta instalación (un voto por teléfono y patrón; no identifica a la persona). */
    private fun voterId(): String {
        var id = _state.value.settings.installId
        if (id.isBlank()) {
            id = java.util.UUID.randomUUID().toString()
            updateSettings { it.copy(installId = id) }
        }
        return CloudClient.voterHash(id)
    }

    // ---------------- Precios de mercado (backend: cotizaciones > Gemini > referencia) ----------------

    private fun requestPrices(keys: Collection<String>, then: () -> Unit) {
        if (!cloud.enabled) return
        val st = _state.value
        val missing = synchronized(requestedPrices) {
            keys.filter { it !in st.prices && it !in requestedPrices }.distinct().also { requestedPrices += it }
        }
        if (missing.isEmpty()) return
        val profile = st.profile
        scope.launch(Dispatchers.IO) {
            val got = missing.chunked(10).flatMap { cloud.estimatePrices(profile, it, currentYear()).values }
            if (got.isNotEmpty() && _state.value.profile == profile) {
                _state.update { s -> s.copy(prices = s.prices + got.associateBy { it.key }) }
                then()
            }
            val failed = missing - got.map { it.key }.toSet()
            if (failed.isNotEmpty()) {
                delay(120_000)  // sin internet o backend caído: reintentar en 2 minutos, no en cada ciclo
                synchronized(requestedPrices) { requestedPrices -= failed.toSet() }
            }
        }
    }

    private fun pricesForAnalysis(result: AnalysisResult) {
        val keys = result.findings
            .filter { it.finding.severity >= Severity.WATCH }
            .flatMap { pf -> pf.causes.filter { it.probability >= 0.18 }.map { it.repair.key } }
        requestPrices(keys) { analyze() }
    }

    // ---------------- Proyección de 6 meses (modo compra) ----------------

    fun runForecast(dashboardKm: Int?, kmNext6m: Int, hasHistory: Boolean) {
        updateSettings { it.copy(dashboardKm = dashboardKm, kmNext6m = kmNext6m, hasServiceHistory = hasHistory) }
        _state.update { it.copy(forecastLoading = true) }
        scope.launch(Dispatchers.IO) {
            try {
                val st = _state.value
                val year = currentYear()
                val km = st.mileage(year).bestKm ?: MileageCheck.estimateFromAge(st.profile.year, year) ?: 100_000
                val cloudFc = if (cloud.enabled) cloud.forecast(st.profile, km, kmNext6m, hasHistory) else null
                // Primera pasada local para saber qué mantenciones pedir al backend con precio de mercado
                fun compute(market: Map<String, MarketPrice>) = ForecastEngine.forecast(
                    ForecastInput(st.profile, km, kmNext6m, hasHistory, _state.value.analysis, cloudFc, market, year),
                )
                var market = _state.value.prices
                val draft = compute(market)
                val needPrices = draft.lines.filter { it.source == PriceSource.LOCAL && it.key in cl.faro.diagnosis.RepairCatalog.items }
                    .map { it.key }.filter { it !in market }
                if (cloud.enabled && needPrices.isNotEmpty()) {
                    val got = needPrices.chunked(10).flatMap { cloud.estimatePrices(st.profile, it, year).values }
                    market = market + got.associateBy { it.key }
                    _state.update { it.copy(prices = market) }
                }
                _state.update { it.copy(forecast = compute(market)) }
            } finally {
                _state.update { it.copy(forecastLoading = false) }
            }
        }
    }

    private fun currentYear() = Calendar.getInstance().get(Calendar.YEAR)

    private fun onVin(vin: String) {
        val info = VinDecoder.decode(vin, currentYear())
        if (!info.valid) return
        val current = _state.value.profile
        if (current.vin == info.vin && current.userConfirmed) return
        if (_state.value.simulated) {
            // Modo demo: muestra el auto de ejemplo sin borrar el tuyo ni gastar consultas a Gemini
            setProfile(VinDecoder.toProfile(info, null), persist = false)
            return
        }
        // ¿Es un auto del garaje? Se abre ese. ¿Es nuevo? Se crea uno sin tocar los demás.
        val known = synchronized(this) { garage.byVin(info.vin) }
        when {
            known != null && known.id != _state.value.activeCarId -> switchCar(known.id)
            known == null && current.vin.isNotBlank() && current.vin != info.vin -> addCar()
            known == null && current.vin.isBlank() && !(activeRecord()?.isEmpty ?: true) && current.model.isNotBlank() -> addCar()
        }
        val now = _state.value.profile
        if (now.vin == info.vin && now.userConfirmed) return
        setProfile(VinDecoder.toProfile(info, now))
        lookupVin(info.vin)
    }

    /**
     * El auto no entregó el VIN: se reconoce por su huella (protocolo + sensores). Nunca se guardan los datos
     * de un auto en la ficha de otro: si la huella no calza con el auto activo, se busca en el garaje o se crea uno nuevo.
     */
    private fun identifyWithoutVin(fingerprint: String) {
        val active = activeRecord()
        val match = synchronized(this) { garage.byFingerprint(fingerprint) }
        when {
            match != null && match.id != active?.id -> switchCar(match.id)
            match != null -> Unit                                       // es el mismo auto de siempre
            active == null || active.isEmpty -> Unit                    // ficha vacía: se usa para este auto
            else -> {
                addCar()
                _state.update { it.copy(askWhichCar = true) }           // se ofrece elegir si en verdad era otro del garaje
            }
        }
    }

    /** VIN escrito a mano en la pantalla Vehículo: decodifica, guarda y busca su ficha. */
    fun searchVin(vin: String) {
        val info = VinDecoder.decode(vin, currentYear())
        if (!info.valid) return
        setProfile(VinDecoder.toProfile(info, _state.value.profile))
        lookupVin(info.vin, refresh = true)   // pedido explícito: no usar una ficha vieja de la caché
    }

    /** Ficha técnica desde el VIN (NHTSA + Gemini) para completar modelo, motor, combustible y distribución. */
    fun lookupVin(vin: String, refresh: Boolean = false) {
        if (!cloud.enabled || vin.length != 17 || _state.value.vinLookupLoading) return
        _state.update { it.copy(vinLookupLoading = true, vinLookupMessage = "") }
        scope.launch(Dispatchers.IO) {
            try {
                val p = _state.value.profile
                val lookup = cloud.vehicleInfo(vin, p.make, p.year.takeIf { it > 0 }, refresh)
                if (lookup == null) {
                    _state.update { it.copy(vinLookupMessage = "No se encontró la ficha de este VIN. Completa los datos a mano.") }
                    return@launch
                }
                val current = _state.value.profile
                if (current.vin.isBlank() || current.vin == vin) setProfile(lookup.applyTo(current.copy(vin = vin)))
                _state.update {
                    it.copy(
                        vinLookup = lookup,
                        vinLookupMessage = when {
                            lookup.aiProblem != null -> "La IA no pudo completar la ficha: ${lookup.aiProblem}."
                            lookup.isElectric -> "Auto eléctrico: el diagnóstico de motor no aplica."
                            else -> ""
                        },
                    )
                }
                analyze()
            } finally {
                _state.update { it.copy(vinLookupLoading = false) }
            }
        }
    }

    private suspend fun runSession(t: ObdTransport) {
        synchronized(samples) { samples.clear() }
        sessionStart = System.currentTimeMillis()
        lastHistorySave = 0L
        _state.update {
            it.copy(
                phase = Phase.CONNECTING, message = "Conectando con ${t.description}…", source = t.description,
                simulated = t.isSimulated, live = emptyMap(), trends = emptyMap(), analysis = null,
                storedDtcs = emptyList(), pendingDtcs = emptyList(), monitor = null, askWhichCar = false, guided = null,
                guidedResults = emptyMap(), expert = null, expertMessage = "",
                odometer = null, scanSteps = ScanSteps.initial(), brand = null,
            )
        }
        try {
            step("connect", StepStatus.ACTIVE)
            t.connect()
            step("connect", StepStatus.DONE)
            val elm = Elm327(t)
            message("Inicializando adaptador ELM327…")
            step("adapter", StepStatus.ACTIVE)
            elm.initialize()
            step("adapter", StepStatus.DONE, elm.adapterName.ifBlank { "Escáner ELM327" } + if (elm.canBatch) " · lectura rápida" else "")
            message("Detectando sensores disponibles…")
            step("sensors", StepStatus.ACTIVE)
            val pids = elm.supportedPids()
            val sensors = Sensor.entries.filter { it.pid > 0 && it.pid in pids }
            step("sensors", StepStatus.DONE, "Tu auto entrega ${sensors.size} datos")
            message("Leyendo VIN…")
            step("vin", StepStatus.ACTIVE)
            val vin = runCatching { elm.readVin() }.getOrNull()
                ?: if (!t.isSimulated) runCatching { elm.readVinUds() }.getOrNull() else null
            step("vin", if (vin != null) StepStatus.DONE else StepStatus.SKIPPED, if (vin != null) "Lo reconocimos" else "No la entregó")
            val fingerprint = "${elm.protocolDescription}|" + pids.sorted().joinToString(",") { "%02X".format(it) }
            sessionFingerprint = if (t.isSimulated) "" else fingerprint
            if (vin != null) onVin(vin)
            else if (!t.isSimulated) identifyWithoutVin(fingerprint)
            if (!t.isSimulated) persistActive { it.copy(fingerprint = fingerprint) }
            _state.update {
                it.copy(vin = vin, protocol = elm.protocolDescription, supported = sensors + Sensor.BATTERY_VOLTAGE,
                    supportedPids = pids, selfTests = null, selfTestsMessage = "", ecuInfo = null, permanentDtcs = emptyList(),
                    adapterName = elm.adapterName, adapterFast = elm.canBatch, canScanModules = elm.canScanModules,
                    modules = null, modulesMessage = "", evapSupported = null, evapMessage = "")
            }
            step("codes", StepStatus.ACTIVE)
            readCodes(elm)
            val nCodes = _state.value.let { (it.storedDtcs + it.pendingDtcs + it.permanentDtcs).distinct().size }
            step("codes", StepStatus.DONE, if (nCodes == 0) "Ningún aviso guardado" else "$nCodes ${if (nCodes == 1) "aviso" else "avisos"} guardados")
            message("Buscando el kilometraje…")
            step("km", StepStatus.ACTIVE)
            // catálogo de datos de fábrica de la marca (Mitsubishi, Suzuki…), si lo hay
            val brandProfile = if (!t.isSimulated && elm.canScanModules) cl.faro.brand.BrandCatalog.forVehicle(_state.value.profile.make, vin) else null
            val odo = runCatching { elm.readOdometer(pids, _state.value.profile.make) }.getOrNull()
                ?: brandProfile?.let { bp -> runCatching { brandOdometer(elm, bp) }.getOrNull() }
            _state.update { it.copy(odometer = odo) }
            step("km", if (odo != null) StepStatus.DONE else StepStatus.SKIPPED,
                odo?.let { "${cl.faro.purchase.MileageCheck.fmt(it.km)} km · ${it.source}" } ?: "Tu auto no lo entrega; puedes anotar el del tablero")
            message("Leyendo software del motor…")
            val ecu = runCatching { elm.readEcuInfo() }.getOrNull()
            step("live", StepStatus.ACTIVE)
            _state.update { it.copy(ecuInfo = ecu, phase = Phase.MONITORING, message = "Monitoreando en vivo") }

            val fast = sensors.filter { it.fast }
            val slow = sensors.filter { !it.fast }
            val latest = mutableMapOf<Sensor, Double>()
            var cycle = 0
            var failures = 0
            var recoveries = 0
            var lastOk = System.currentTimeMillis()
            var slowIdx = 0
            var readCount = 0L
            var readWindow = 0L
            var brandFast = 0L
            var brandSlow = 0L
            var brandWheels = 0L
            val wheelHistory = ArrayDeque<List<Double>>()
            while (currentCoroutineContext().isActive) {
                // pedidos puntuales (autodiagnóstico, etc.)
                while (true) {
                    val req = requests.tryReceive().getOrNull() ?: break
                    runCatching { req(elm) }
                }
                val guided = _state.value.guided?.takeIf { it.running }
                val toRead = if (guided != null) {
                    // durante una prueba guiada se leen solo sus sensores, lo más rápido posible
                    guided.test.sensors.filter { it == Sensor.BATTERY_VOLTAGE || it in sensors }
                } else {
                    // los sensores lentos se reparten de a 3 por ciclo para no frenar la lectura en vivo
                    val chunk = if (slow.isEmpty()) emptyList() else List(minOf(3, slow.size)) { slow[(slowIdx + it) % slow.size] }
                    slowIdx = (slowIdx + chunk.size) % maxOf(1, slow.size)
                    // los síntomas marcados suben sus sensores a la lectura de cada vuelta
                    val focus = cl.faro.diagnosis.Symptoms.focusSensors(_state.value.symptoms)
                    val extra = sensors.filter { it in focus && it !in fast && it !in chunk }
                    val volt = cycle % 8 == 0 || Sensor.BATTERY_VOLTAGE in focus
                    fast + extra + chunk + (if (volt) listOf(Sensor.BATTERY_VOLTAGE) else emptyList())
                }
                // OBDLink (STN): varios sensores por pedido; ELM327: uno por uno
                try {
                    val got = elm.readMany(toRead)
                    latest.putAll(got)
                    failures = 0
                    lastOk = System.currentTimeMillis()
                    if (recoveries > 0 && _state.value.message.startsWith("Reconectando")) _state.update { it.copy(message = "Monitoreando en vivo") }
                    readCount += got.size
                    val now = System.currentTimeMillis()
                    if (readWindow == 0L) readWindow = now
                    if (now - readWindow >= 3_000) {
                        val rps = (readCount * 1000 / (now - readWindow)).toInt()
                        _state.update { it.copy(readsPerSecond = rps, adapterFast = elm.canBatch) }
                        readCount = 0; readWindow = now
                    }
                } catch (e: ObdTimeoutException) {
                    // Antes de rendirse: ¿responde el escáner? Si sí, es el auto el que calló y se reintenta la comunicación.
                    if (++failures >= 6 && System.currentTimeMillis() - lastOk > 8_000) {
                        cl.faro.obd.TechLog.add("6 lecturas sin respuesta: verificando escáner")
                        if (!elm.adapterAlive()) throw ObdException("El escáner dejó de responder. Revisa que siga enchufado y vuelve a conectar.")
                        if (recoveries >= 3) throw ObdException("El auto dejó de responder. ¿Apagaste el contacto? Vuelve a conectar cuando esté en ON.")
                        recoveries++
                        _state.update { it.copy(message = "Reconectando con el auto ($recoveries de 3)…") }
                        val ok = elm.reconnectCar()
                        cl.faro.obd.TechLog.add("reconexión con el auto: ${if (ok) "ok" else "sin respuesta"}")
                        failures = 0
                        lastOk = System.currentTimeMillis()
                    }
                }
                if (guided == null && cycle % 120 == 60) readCodes(elm)

                // Datos de fábrica de la marca: se exploran una vez por sesión y luego se leen de a poco
                if (brandProfile != null && guided == null && cycle >= 30) {
                    val now = System.currentTimeMillis()
                    val bs = _state.value.brand
                    if (bs == null) {
                        _state.update { it.copy(brand = cl.faro.brand.BrandState(brand = brandProfile.name, exploring = true, credit = brandProfile.credit)) }
                        val got = runCatching { elm.readBrand(brandProfile.commands, probe = true) }.getOrDefault(emptyMap())
                        mergeBrand(brandProfile, got, latest, wheelHistory, supported = got.keys.toList())
                        brandFast = now + 15_000; brandSlow = now + 120_000; brandWheels = now + 4_000
                    } else if (bs.supported.isNotEmpty()) {
                        val moving = (latest[Sensor.SPEED] ?: 0.0) > 25
                        val due = when {
                            now >= brandSlow -> { brandSlow = now + 120_000; brandFast = now + 15_000; bs.supported }
                            now >= brandFast -> { brandFast = now + 15_000; bs.supported.filter { it.freq <= 5 } }
                            // las ruedas se leen más seguido cuando el auto avanza, para comparar su giro
                            moving && now >= brandWheels -> bs.supported.filter { c -> c.signals.any { it.group == "Ruedas" } }
                            else -> emptyList()
                        }
                        if (due.isNotEmpty()) {
                            brandWheels = now + 4_000
                            val got = runCatching { elm.readBrand(due) }.getOrDefault(emptyMap())
                            mergeBrand(brandProfile, got, latest, wheelHistory)
                        }
                    }
                }

                val sample = Sample(System.currentTimeMillis(), latest.toMap())
                val trends = synchronized(samples) {
                    samples.addLast(sample)
                    while (samples.size > MAX_SAMPLES) samples.removeFirst()
                    val tail = samples.takeLast(TREND_POINTS)
                    latest.keys.associateWith { k -> tail.mapNotNull { it[k] } }
                }
                _state.update { it.copy(live = sample.v, trends = trends) }
                if (guided != null) stepGuided(guided, sample)
                else if (cycle % 5 == 0) analyze()
                cycle++
                delay(if (t.isSimulated) 250 else if (guided != null) 0 else 40)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(phase = Phase.ERROR, message = e.message ?: "Error de comunicación") }
        } finally {
            runCatching { t.close() }
            // pedidos que quedaron sin atender (la conexión se cortó)
            while (requests.tryReceive().isSuccess) Unit
            _state.update { it.copy(guided = it.guided?.takeIf { g -> !g.running }, selfTestsLoading = false) }
            if (t.isSimulated) {
                // al terminar la demo vuelve el auto real
                activeRecord()?.let { car -> _state.update { it.copy(history = car.history) }; setProfile(car.profile, persist = false) }
            } else {
                _state.value.analysis?.let { result ->
                    val st = _state.value
                    val snapshot = synchronized(samples) { samples.toList() }
                    val input = AnalysisInput(snapshot, st.storedDtcs, st.pendingDtcs, st.monitor, st.profile, st.ranges, st.permanentDtcs, st.selfTests.orEmpty())
                    saveHistory(result, input, force = true)
                }
                uploadSession()
            }
        }
    }

    /** Kilometraje desde el tablero u otro computador, con los comandos de fábrica de la marca. Se prefiere el tablero. */
    private suspend fun brandOdometer(elm: Elm327, bp: cl.faro.brand.BrandProfile): cl.faro.obd.OdometerReading? {
        val values = elm.readBrand(bp.odometerCommands(), probe = true).values.fold(emptyMap<String, Double>()) { a, m -> a + m }
        val found = cl.faro.brand.BrandRules.odometers(values, bp.signals)
        val best = found.firstOrNull { it.first == "el tablero" } ?: found.firstOrNull() ?: return null
        val km = best.second.firstOrNull() ?: return null
        return cl.faro.obd.OdometerReading(km, "${best.first.replaceFirstChar { it.uppercase() }} (${bp.name})")
    }

    private fun mergeBrand(
        bp: cl.faro.brand.BrandProfile,
        got: Map<cl.faro.brand.BrandCommand, Map<String, Double>>,
        latest: Map<Sensor, Double>,
        wheelHistory: ArrayDeque<List<Double>>,
        supported: List<cl.faro.brand.BrandCommand>? = null,
    ) {
        val fresh = got.values.fold(emptyMap<String, Double>()) { a, m -> a + m }
        cl.faro.brand.BrandRules.wheels(fresh, bp.signals)?.let { w ->
            wheelHistory.addLast(w)
            while (wheelHistory.size > 20) wheelHistory.removeFirst()
        }
        _state.update { st ->
            val prev = st.brand ?: cl.faro.brand.BrandState(brand = bp.name, credit = bp.credit)
            val values = prev.values + fresh
            val obdKm = latest[Sensor.ODOMETER]?.toInt()
            st.copy(
                brand = prev.copy(
                    supported = supported ?: prev.supported, values = values, exploring = false,
                    findings = cl.faro.brand.BrandRules.evaluate(values, bp.signals, obdKm, wheelHistory.toList()),
                ),
            )
        }
    }

    private suspend fun readCodes(elm: Elm327) {
        val stored = runCatching { elm.readStoredDtcs() }.getOrDefault(emptyList())
        val pending = runCatching { elm.readPendingDtcs() }.getOrDefault(emptyList())
        val permanent = runCatching { elm.readPermanentDtcs() }.getOrDefault(emptyList())
        val monitor = runCatching { elm.readMonitorStatus() }.getOrNull()
        _state.update { it.copy(storedDtcs = stored, pendingDtcs = pending, permanentDtcs = permanent, monitor = monitor) }
    }

    // ---------------- Pruebas ----------------

    /** Autodiagnóstico del auto (modo 06): resultados de las pruebas que la ECU se hace a sí misma. */
    fun runSelfTests() {
        val st = _state.value
        if (st.phase != Phase.MONITORING || st.selfTestsLoading) return
        _state.update { it.copy(selfTestsLoading = true, selfTestsMessage = "") }
        requests.trySend { elm ->
            val res = runCatching { elm.readTestResults() }.getOrNull()
            _state.update {
                it.copy(
                    selfTestsLoading = false, selfTests = res,
                    selfTestsMessage = when {
                        res == null && !elm.isCan -> "Tu auto usa un protocolo antiguo (sin CAN): no entrega resultados de autodiagnóstico."
                        res == null -> "Tu auto no entregó resultados de autodiagnóstico."
                        res.isEmpty() -> "Tu auto aún no tiene resultados: se generan después de manejar un rato (15–20 min de uso mixto)."
                        else -> ""
                    },
                )
            }
        }
    }

    // ---------------- Módulos (ABS, airbag, carrocería, transmisión…) ----------------

    /** Busca todas las computadoras del auto y lee sus códigos (solo lectura). Tarda ~30–60 s. */
    fun scanModules() {
        val st = _state.value
        if (st.phase != Phase.MONITORING || st.moduleScanning) return
        if (!st.canScanModules) {
            _state.update { it.copy(modulesMessage = "El escaneo de módulos funciona en autos con CAN de 11 bits (la mayoría 2008 en adelante). Tu auto usa otro protocolo.") }
            return
        }
        _state.update { it.copy(moduleScanning = true, moduleScanDone = 0, moduleScanTotal = cl.faro.obd.Elm327.DEFAULT_SCAN_IDS.size, modulesMessage = "") }
        requests.trySend { elm ->
            try {
                val vag = cl.faro.obd.Vag.isVag(st.profile.make, st.vin ?: st.profile.vin)
                val list = elm.scanModules(
                    onProgress = { done, total -> _state.update { it.copy(moduleScanDone = done, moduleScanTotal = total) } },
                    vag = vag,
                )
                _state.update {
                    it.copy(modules = list, gateway = elm.lastGateway, modulesMessage = if (list.isEmpty())
                        "Ningún módulo respondió al diagnóstico genérico. Prueba con el motor apagado y el contacto en ON; algunos autos protegen sus módulos detrás de un gateway." else "")
                }
            } catch (e: Exception) {
                _state.update { it.copy(modulesMessage = "El escaneo se interrumpió: ${e.message ?: "error"}") }
            } finally {
                _state.update { it.copy(moduleScanning = false) }
            }
        }
    }

    /** Borra los códigos de un módulo (la persona ya confirmó) y los vuelve a leer. */
    fun clearModuleCodes(m: cl.faro.obd.EcuModule) {
        if (_state.value.phase != Phase.MONITORING) return
        _state.update { it.copy(moduleScanning = true, modulesMessage = "") }
        requests.trySend { elm ->
            try {
                val ok = elm.clearModuleCodes(m)
                val fresh = elm.rereadModule(m)
                _state.update { s ->
                    s.copy(modules = s.modules?.map { if (it.requestId == m.requestId) fresh else it },
                        modulesMessage = if (ok) "Códigos de ${m.displayName} borrados. Si la falla sigue, volverán a aparecer."
                        else "${m.displayName} no aceptó el borrado (algunos módulos lo exigen con herramienta del fabricante).")
                }
            } finally {
                _state.update { it.copy(moduleScanning = false) }
            }
        }
    }

    /** Borra los códigos del motor y apaga el check engine (modo 04). */
    fun clearEngineCodes() {
        if (_state.value.phase != Phase.MONITORING) return
        requests.trySend { elm ->
            val ok = elm.clearEngineCodes()
            readCodes(elm)
            _state.update { it.copy(modulesMessage = if (ok) "Check engine borrado. Los autodiagnósticos se reiniciaron: maneja 1–2 días para que vuelvan a completarse." else "El motor no aceptó el borrado (prueba con el motor apagado y contacto en ON).") }
        }
    }

    /** Prueba de fugas EVAP (modo 08): primero se consulta si el auto la permite. */
    fun checkEvap() {
        if (_state.value.phase != Phase.MONITORING) return
        requests.trySend { elm ->
            val ok = elm.evapTestSupported()
            _state.update { it.copy(evapSupported = ok, evapMessage = if (ok) "" else "Tu auto no permite pedir esta prueba desde un scanner genérico (es lo más común).") }
        }
    }

    fun runEvap() {
        if (_state.value.phase != Phase.MONITORING || _state.value.evapSupported != true) return
        requests.trySend { elm ->
            val ok = elm.runEvapTest()
            _state.update { it.copy(evapMessage = if (ok) "El auto aceptó la prueba. El resultado aparece en unos minutos en Autodiagnóstico del auto (EVAP)." else "El auto no aceptó la prueba ahora (suele exigir motor frío, estanque entre 15 % y 85 % y motor apagado).") }
        }
    }

    fun startGuided(test: GuidedTest) {
        if (_state.value.phase != Phase.MONITORING) return
        synchronized(guidedSamples) { guidedSamples.clear() }
        _state.update { it.copy(guided = GuidedRun(test, System.currentTimeMillis())) }
    }

    /**
     * Mecánico experto (IA): interpreta todo lo leído en la sesión, haya o no códigos de falla.
     * Solo se llama cuando la persona lo pide (plan gratis de Gemini, costo 0).
     */
    fun askExpert() {
        val st = _state.value
        if (st.expertLoading) return
        if (!cloud.enabled) {
            _state.update { it.copy(expertMessage = "El mecánico experto necesita el servidor de Faro activo.") }
            return
        }
        val snapshot = synchronized(samples) { samples.toList() }
        if (snapshot.size < 20) {
            _state.update { it.copy(expertMessage = "Faltan datos: deja el auto conectado al menos un minuto, idealmente manejando.") }
            return
        }
        val input = AnalysisInput(snapshot, st.storedDtcs, st.pendingDtcs, st.monitor, st.profile, st.ranges, st.permanentDtcs, st.selfTests.orEmpty(), trendPoints(st.history))
        val summary = cl.faro.diagnosis.ExpertSummary.build(input, st.analysis, st.selfTests, st.guidedResults, st.protocol, st.modules,
            st.symptoms.mapNotNull { cl.faro.diagnosis.Symptoms.byId(it)?.label }, st.symptomsText)
            .let { cl.faro.diagnosis.ExpertSummary.withBrand(it, st.brand) }
            .let { cl.faro.diagnosis.ExpertSummary.withGateway(it, st.gateway) }
        val km = st.mileage(currentYear()).bestKm
        _state.update { it.copy(expertLoading = true, expertMessage = "") }
        scope.launch(Dispatchers.IO) {
            try {
                val (opinion, error) = cloud.expertDiagnosis(st.profile, km, summary)
                _state.update { it.copy(expert = opinion ?: it.expert, expertMessage = error) }
                opinion?.hypotheses?.flatMap { it.repairKeys }?.distinct()?.takeIf { it.isNotEmpty() }?.let { requestPrices(it) {} }
            } finally {
                _state.update { it.copy(expertLoading = false) }
            }
        }
    }

    // ---------------- Cotizaciones de talleres adheridos ----------------

    /** Envía el diagnóstico a los talleres adheridos cercanos. lat/lng ya redondeados; si faltan, se usa la comuna. */
    fun requestQuotes(name: String, phone: String, comuna: String, note: String, lat: Double?, lng: Double?) {
        val st = _state.value
        if (st.quoteSending) return
        if (!cloud.enabled) { _state.update { it.copy(quoteMessage = "Necesitas el servidor de Faro activo.") }; return }
        if (st.simulated) { _state.update { it.copy(quoteMessage = "En modo demo no se envían solicitudes a talleres reales.") }; return }
        val car = activeRecord() ?: return
        updateSettings { it.copy(contactName = name.trim(), contactPhone = phone.trim(), comuna = comuna.trim()) }
        val payload = cl.faro.diagnosis.QuotePayload.build(st.analysis, st.storedDtcs, st.pendingDtcs, st.permanentDtcs, st.expert, st.modules)
        val km = st.mileage(currentYear()).bestKm
        _state.update { it.copy(quoteSending = true, quoteMessage = "") }
        scope.launch(Dispatchers.IO) {
            try {
                val (created, error) = cloud.requestQuotes(car.profile, km, payload, note, name.trim(), phone.trim(), lat, lng, comuna.trim(), voterId())
                if (created == null) { _state.update { it.copy(quoteMessage = error) }; return@launch }
                val rec = cl.faro.data.QuoteRequestRecord(created.id, created.token, car.id, System.currentTimeMillis(), car.title(), created.expiresAt)
                val list = _state.value.quoteRequests.map { it.record } + rec
                store?.saveRequests(list)
                _state.update { s -> s.copy(quoteRequests = s.quoteRequests + QuoteRequestView(rec), quoteMessage = "Solicitud enviada. Los talleres cercanos tienen 72 horas para cotizar.") }
                refreshQuotes()
            } finally {
                _state.update { it.copy(quoteSending = false) }
            }
        }
    }

    private fun updateQuote(id: String, f: (QuoteRequestView) -> QuoteRequestView) =
        _state.update { s -> s.copy(quoteRequests = s.quoteRequests.map { if (it.record.id == id) f(it) else it }) }

    /** Actualiza las ofertas de las solicitudes del auto activo (al abrir la pantalla o al tocar "Actualizar"). */
    fun refreshQuotes() {
        if (!cloud.enabled) return
        val list = _state.value.activeQuotes.take(5)
        for (q in list) {
            updateQuote(q.record.id) { it.copy(loading = true, message = "") }
            scope.launch(Dispatchers.IO) {
                val (status, error) = cloud.requestStatus(q.record.id, q.record.token)
                updateQuote(q.record.id) { it.copy(loading = false, status = status ?: it.status, message = error) }
            }
        }
    }

    fun acceptOffer(requestId: String, offerId: String) {
        val q = _state.value.quoteRequests.firstOrNull { it.record.id == requestId } ?: return
        updateQuote(requestId) { it.copy(loading = true, message = "") }
        scope.launch(Dispatchers.IO) {
            val (status, error) = cloud.acceptOffer(q.record.id, q.record.token, offerId)
            updateQuote(requestId) { it.copy(loading = false, status = status ?: it.status, message = error) }
        }
    }

    fun cancelQuoteRequest(requestId: String) {
        val q = _state.value.quoteRequests.firstOrNull { it.record.id == requestId } ?: return
        updateQuote(requestId) { it.copy(loading = true) }
        scope.launch(Dispatchers.IO) {
            cloud.cancelRequest(q.record.id, q.record.token)
            val (status, _) = cloud.requestStatus(q.record.id, q.record.token)
            updateQuote(requestId) { it.copy(loading = false, status = status ?: it.status) }
        }
    }

    fun cancelGuided() = _state.update { it.copy(guided = null) }

    /** Traduce lo que escribió el dueño a síntomas que el escáner vigila: con IA si hay servidor, si no con palabras clave. */
    fun analyzeSymptoms(text: String) {
        val t = text.trim()
        if (t.length < 3 || _state.value.triageLoading) return
        _state.update { it.copy(symptomsText = t, triageLoading = true) }
        scope.launch(Dispatchers.IO) {
            val local = cl.faro.diagnosis.Symptoms.match(t)
            val triage = if (cloud.enabled) cloud.triageSymptoms(_state.value.profile, t).first ?: local else local
            _state.update { it.copy(triage = triage, symptoms = triage.ids.toSet(), triageLoading = false) }
        }
    }

    fun clearSymptoms() = _state.update { it.copy(symptoms = emptySet(), symptomsText = "", triage = null) }

    fun toggleSymptom(id: String) = _state.update { st ->
        st.copy(symptoms = if (id in st.symptoms) st.symptoms - id else st.symptoms + id)
    }

    private fun stepGuided(run: GuidedRun, sample: Sample) {
        val elapsedMs = sample.t - run.startedAt
        val list = synchronized(guidedSamples) { guidedSamples += sample; guidedSamples.toList() }
        if (elapsedMs < run.test.durationS * 1000L) {
            _state.update { s -> s.copy(guided = s.guided?.takeIf { it.startedAt == run.startedAt }?.copy(elapsedS = (elapsedMs / 1000).toInt())) }
            return
        }
        val verdict = GuidedTests.evaluate(run.test, list, _state.value.profile)
        _state.update { s ->
            s.copy(
                guided = s.guided?.takeIf { it.startedAt == run.startedAt }?.copy(elapsedS = run.test.durationS, verdict = verdict),
                guidedResults = if (verdict.level == cl.faro.diagnosis.TestLevel.INCONCLUSIVE) s.guidedResults else s.guidedResults + (run.test.id to verdict),
            )
        }
        val keys = verdict.repairKeys
        if (keys.isNotEmpty()) requestPrices(keys) {}
    }

    private fun message(m: String) = _state.update { it.copy(message = m) }

    private fun step(id: String, status: StepStatus, detail: String = "") = _state.update { st ->
        st.copy(scanSteps = st.scanSteps.map { if (it.id == id) it.copy(status = status, detail = detail.ifBlank { it.detail }) else it })
    }

    private fun analyze() {
        val snapshot = synchronized(samples) { samples.toList() }
        if (snapshot.isEmpty()) return
        val st = _state.value
        val input = AnalysisInput(snapshot, st.storedDtcs, st.pendingDtcs, st.monitor, st.profile, st.ranges, st.permanentDtcs, st.selfTests.orEmpty(), trendPoints(st.history))
        val result = DiagnosisEngine.analyze(input, System.currentTimeMillis(), currentYear(), st.prices)
        _state.update { it.copy(analysis = result) }
        if (st.scanSteps.any { it.id == "live" && it.status == StepStatus.ACTIVE }) step("live", StepStatus.DONE, "Primer análisis listo")
        saveHistory(result, input, force = false)
        pricesForAnalysis(result)
    }

    /** Sube el resumen anónimo de la sesión SOLO si el usuario lo autorizó (opt-in). */
    private fun uploadSession() {
        val st = _state.value
        val result = st.analysis ?: return
        if (st.simulated) return
        val why = when {
            !st.settings.shareData -> "off"
            !cloud.enabled -> "fail"
            st.profile.vin.length != 17 -> "novin"
            result.sampleCount < 20 -> "short"
            else -> null
        }
        if (why != null) { markUpload(why); return }
        val snapshot = synchronized(samples) { samples.toList() }
        val input = AnalysisInput(snapshot, st.storedDtcs, st.pendingDtcs, st.monitor, st.profile, st.ranges)
        val mileage = st.mileage(currentYear())
        val source = when {
            mileage.ecuKm != null -> "ecu"
            mileage.dashboardKm != null -> "dashboard"
            else -> "unknown"
        }
        scope.launch(Dispatchers.IO) {
            val ok = runCatching { cloud.ingest(st.profile, input, result, mileage.bestKm, source, BuildConfig.VERSION_NAME) }.getOrDefault(false)
            markUpload(if (ok) "ok" else "fail")
        }
    }

    /** Anota en el último registro de la sesión si se subió al registro (y si no, por qué). */
    private fun markUpload(status: String) {
        val h = _state.value.history
        if (h.isEmpty() || sessionStart == 0L || h.last().timestamp < sessionStart) return
        val list = h.dropLast(1) + h.last().copy(upload = status)
        _state.update { it.copy(history = list) }
        persistActive { it.copy(history = list) }
    }

    /** Historial guardado → puntos para las tendencias del diagnóstico. */
    private fun trendPoints(history: List<HealthRecord>) =
        history.filter { it.metrics.isNotEmpty() || it.pending.isNotEmpty() }
            .map { cl.faro.diagnosis.TrendPoint(it.timestamp, it.metrics, it.pending) }

    private fun saveHistory(result: AnalysisResult, input: AnalysisInput?, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastHistorySave < HISTORY_INTERVAL_MS) return
        // al terminar se guarda siempre (aunque la sesión haya sido corta); durante la sesión, con datos suficientes
        if (result.sampleCount < (if (force) 3 else 20)) return
        lastHistorySave = now
        val st = _state.value
        val rec = HealthRecord(
            timestamp = now,
            score = result.health.score,
            label = result.health.label,
            topIssue = result.nextRepair?.finding?.title,
            costMin = result.nextRepair?.cost?.min,
            costMax = result.nextRepair?.cost?.max,
            dtcs = st.storedDtcs + st.pendingDtcs,
            pending = st.pendingDtcs,
            metrics = input?.let { cl.faro.diagnosis.SessionMetrics.compute(it) }.orEmpty(),
            systems = result.health.bySystem.mapKeys { it.key.name },
            km = st.mileage(currentYear()).bestKm,
        )
        if (st.simulated) return   // la demo no ensucia el historial de tu auto
        // durante la sesión se reemplaza el registro de esta misma sesión en vez de sumar uno por minuto
        val base = st.history.let { h -> if (h.isNotEmpty() && sessionStart > 0 && h.last().timestamp >= sessionStart) h.dropLast(1) else h }
        val list = (base + rec).takeLast(Store.MAX_HISTORY)
        _state.update { it.copy(history = list) }
        persistActive { it.copy(history = list, lastSeen = now) }
    }


}
