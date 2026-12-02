package cl.faro.monitor

import android.content.Context
import cl.faro.BuildConfig
import cl.faro.cloud.CloudClient
import cl.faro.data.AppSettings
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
) {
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

    val isActive: Boolean get() = job?.isActive == true

    fun init(context: Context) {
        if (store != null) return
        val s = Store(context.applicationContext)
        store = s
        val p = s.loadProfile()
        _state.update {
            it.copy(
                profile = p, ranges = RangeProfileFactory.build(p), history = s.loadHistory(),
                settings = s.loadSettings(), cloudEnabled = cloud.enabled,
            )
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
        setProfile(p.copy(userConfirmed = true))
        scope.launch { analyze() }
    }

    fun clearHistory() {
        store?.saveHistory(emptyList())
        _state.update { it.copy(history = emptyList()) }
    }

    private fun setProfile(p: VehicleProfile) {
        store?.saveProfile(p)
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
        setProfile(VinDecoder.toProfile(info, current))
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
                storedDtcs = emptyList(), pendingDtcs = emptyList(), monitor = null,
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
            _state.update { it.copy(vin = vin, protocol = elm.protocolDescription, supported = sensors + Sensor.BATTERY_VOLTAGE) }
            readCodes(elm)
            _state.update { it.copy(phase = Phase.MONITORING, message = "Monitoreando en vivo") }

            val fast = sensors.filter { it.fast }
            val slow = sensors.filter { !it.fast }
            val latest = mutableMapOf<Sensor, Double>()
            var cycle = 0
            var failures = 0
            while (currentCoroutineContext().isActive) {
                val toRead = if (cycle % 8 == 0) fast + slow + Sensor.BATTERY_VOLTAGE else fast
                for (s in toRead) {
                    try {
                        elm.readSensor(s)?.let { latest[s] = it }
                        failures = 0
                    } catch (e: ObdTimeoutException) {
                        if (++failures >= 6) throw ObdException("El adaptador dejó de responder. ¿Se apagó el auto?")
                    }
                }
                if (cycle % 120 == 60) readCodes(elm)

                val sample = Sample(System.currentTimeMillis(), latest.toMap())
                val trends = synchronized(samples) {
                    samples.addLast(sample)
                    while (samples.size > MAX_SAMPLES) samples.removeFirst()
                    val tail = samples.takeLast(TREND_POINTS)
                    latest.keys.associateWith { k -> tail.mapNotNull { it[k] } }
                }
                _state.update { it.copy(live = sample.v, trends = trends) }
                if (cycle % 5 == 0) analyze()
                cycle++
                delay(if (t.isSimulated) 250 else 40)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(phase = Phase.ERROR, message = e.message ?: "Error de comunicación") }
        } finally {
            t.close()
            _state.value.analysis?.let { saveHistory(it, force = true) }
            uploadSession()
        }
    }

    private suspend fun readCodes(elm: Elm327) {
        val stored = runCatching { elm.readStoredDtcs() }.getOrDefault(emptyList())
        val pending = runCatching { elm.readPendingDtcs() }.getOrDefault(emptyList())
        val monitor = runCatching { elm.readMonitorStatus() }.getOrNull()
        _state.update { it.copy(storedDtcs = stored, pendingDtcs = pending, monitor = monitor) }
    }

    private fun message(m: String) = _state.update { it.copy(message = m) }

    private fun analyze() {
        val snapshot = synchronized(samples) { samples.toList() }
        if (snapshot.isEmpty()) return
        val st = _state.value
        val input = AnalysisInput(snapshot, st.storedDtcs, st.pendingDtcs, st.monitor, st.profile, st.ranges)
        val result = DiagnosisEngine.analyze(input, System.currentTimeMillis(), currentYear(), st.prices)
        _state.update { it.copy(analysis = result) }
        saveHistory(result, force = false)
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

    private fun saveHistory(result: AnalysisResult, force: Boolean) {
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
        )
        val list = (st.history + rec).takeLast(Store.MAX_HISTORY)
        store?.saveHistory(list)
        _state.update { it.copy(history = list) }
    }
}
