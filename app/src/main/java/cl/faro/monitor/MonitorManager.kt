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
) {
    val coverage: Coverage get() = Coverage.of(supportedPids)
    val activeCar: CarRecord? get() = cars.firstOrNull { it.id == activeCarId }

    /** Kilometraje: computador del motor (PID A6) si existe; si no, el del tablero ingresado por el usuario. */
    fun mileage(currentYear: Int): MileageReport =
        MileageCheck.evaluate(live[Sensor.ODOMETER], settings.dashboardKm, profile.year, currentYear)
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
        job = scope.launch { runSession(transport) }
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
        if (id == null) addCar() else switchCar(id)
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
        _state.update {
            it.copy(
                phase = Phase.CONNECTING, message = "Conectando con ${t.description}…", source = t.description,
                simulated = t.isSimulated, live = emptyMap(), trends = emptyMap(), analysis = null,
                storedDtcs = emptyList(), pendingDtcs = emptyList(), monitor = null, askWhichCar = false, guided = null,
                guidedResults = emptyMap(), expert = null, expertMessage = "",
            )
        }
        try {
            t.connect()
            val elm = Elm327(t)
            message("Inicializando adaptador ELM327…")
            elm.initialize()
            message("Detectando sensores disponibles…")
            val pids = elm.supportedPids()
            val sensors = Sensor.entries.filter { it.pid > 0 && it.pid in pids }
            message("Leyendo VIN…")
            val vin = runCatching { elm.readVin() }.getOrNull()
            if (vin != null) onVin(vin)
            else if (!t.isSimulated) {
                // Sin VIN no sabemos qué auto es: si hay dudas, se pregunta en vez de usar la ficha de otro
                val st0 = _state.value
                if (st0.cars.size > 1 || st0.profile.vin.isNotBlank()) _state.update { it.copy(askWhichCar = true) }
            }
            _state.update {
                it.copy(vin = vin, protocol = elm.protocolDescription, supported = sensors + Sensor.BATTERY_VOLTAGE,
                    supportedPids = pids, selfTests = null, selfTestsMessage = "", ecuInfo = null, permanentDtcs = emptyList())
            }
            readCodes(elm)
            message("Leyendo software del motor…")
            val ecu = runCatching { elm.readEcuInfo() }.getOrNull()
            _state.update { it.copy(ecuInfo = ecu, phase = Phase.MONITORING, message = "Monitoreando en vivo") }

            val fast = sensors.filter { it.fast }
            val slow = sensors.filter { !it.fast }
            val latest = mutableMapOf<Sensor, Double>()
            var cycle = 0
            var failures = 0
            var slowIdx = 0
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
                    fast + chunk + (if (cycle % 8 == 0) listOf(Sensor.BATTERY_VOLTAGE) else emptyList())
                }
                for (s in toRead) {
                    try {
                        elm.readSensor(s)?.let { latest[s] = it }
                        failures = 0
                    } catch (e: ObdTimeoutException) {
                        if (++failures >= 6) throw ObdException("El adaptador dejó de responder. ¿Se apagó el auto?")
                    }
                }
                if (guided == null && cycle % 120 == 60) readCodes(elm)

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
        val summary = cl.faro.diagnosis.ExpertSummary.build(input, st.analysis, st.selfTests, st.guidedResults, st.protocol)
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

    fun cancelGuided() = _state.update { it.copy(guided = null) }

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

    private fun analyze() {
        val snapshot = synchronized(samples) { samples.toList() }
        if (snapshot.isEmpty()) return
        val st = _state.value
        val input = AnalysisInput(snapshot, st.storedDtcs, st.pendingDtcs, st.monitor, st.profile, st.ranges, st.permanentDtcs, st.selfTests.orEmpty(), trendPoints(st.history))
        val result = DiagnosisEngine.analyze(input, System.currentTimeMillis(), currentYear(), st.prices)
        _state.update { it.copy(analysis = result) }
        saveHistory(result, input, force = false)
        pricesForAnalysis(result)
    }

    /** Sube el resumen anónimo de la sesión SOLO si el usuario lo autorizó (opt-in). */
    private fun uploadSession() {
        val st = _state.value
        val result = st.analysis ?: return
        if (st.simulated || !st.settings.shareData || !cloud.enabled || result.sampleCount < 60) return
        val snapshot = synchronized(samples) { samples.toList() }
        val input = AnalysisInput(snapshot, st.storedDtcs, st.pendingDtcs, st.monitor, st.profile, st.ranges)
        val mileage = st.mileage(currentYear())
        val source = when {
            mileage.ecuKm != null -> "ecu"
            mileage.dashboardKm != null -> "dashboard"
            else -> "unknown"
        }
        scope.launch(Dispatchers.IO) {
            runCatching { cloud.ingest(st.profile, input, result, mileage.bestKm, source, BuildConfig.VERSION_NAME) }
        }
    }

    /** Historial guardado → puntos para las tendencias del diagnóstico. */
    private fun trendPoints(history: List<HealthRecord>) =
        history.filter { it.metrics.isNotEmpty() || it.pending.isNotEmpty() }
            .map { cl.faro.diagnosis.TrendPoint(it.timestamp, it.metrics, it.pending) }

    private fun saveHistory(result: AnalysisResult, input: AnalysisInput?, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastHistorySave < HISTORY_INTERVAL_MS) return
        if (result.sampleCount < 20) return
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
        )
        if (st.simulated) return   // la demo no ensucia el historial de tu auto
        val list = (st.history + rec).takeLast(Store.MAX_HISTORY)
        _state.update { it.copy(history = list) }
        persistActive { it.copy(history = list, lastSeen = now) }
    }
}
