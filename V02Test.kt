package cl.faro

import cl.faro.cloud.CloudClient
import cl.faro.diagnosis.AnalysisInput
import cl.faro.diagnosis.DiagnosisEngine
import cl.faro.diagnosis.MarketPrice
import cl.faro.diagnosis.PriceSource
import cl.faro.diagnosis.Sample
import cl.faro.diagnosis.Severity
import cl.faro.obd.Elm327
import cl.faro.obd.Sensor
import cl.faro.obd.SimulatedTransport
import cl.faro.purchase.CloudForecast
import cl.faro.purchase.CloudForecastItem
import cl.faro.purchase.ForecastCategory
import cl.faro.purchase.ForecastEngine
import cl.faro.purchase.ForecastInput
import cl.faro.purchase.MileageCheck
import cl.faro.vehicle.RangeProfileFactory
import cl.faro.vehicle.VinDecoder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

class V02Test {

    private val profile = VinDecoder.toProfile(VinDecoder.decode("KMHCT41BAEU123456", 2026), null).copy(model = "Accent")

    private fun alternatorAnalysis() = runBlocking {
        var now = 1_000_000L
        val t = SimulatedTransport(SimulatedTransport.Scenario.WEAK_ALTERNATOR, clock = { now }, latencyMs = 0)
        t.connect()
        val elm = Elm327(t); elm.initialize()
        val sensors = Sensor.entries.filter { it.pid > 0 && it.pid in elm.supportedPids() }
        val latest = mutableMapOf<Sensor, Double>()
        val samples = mutableListOf<Sample>()
        repeat(600) { c ->
            for (s in if (c % 8 == 0) sensors + Sensor.BATTERY_VOLTAGE else sensors.filter { it.fast }) {
                elm.readSensor(s)?.let { latest[s] = it }; now += 60
            }
            samples += Sample(now, latest.toMap())
        }
        AnalysisInput(samples, emptyList(), emptyList(), null, profile, RangeProfileFactory.build(profile))
    }

    @Test fun marketPriceOverridesLocal() {
        val input = alternatorAnalysis()
        val market = mapOf("alternator" to MarketPrice("alternator", 200_000, 300_000, PriceSource.AI))
        val r = DiagnosisEngine.analyze(input, 0, 2026, market)
        val alt = r.nextRepair!!.causes.first()
        assertEquals("alternator", alt.repair.key)
        assertEquals(PriceSource.AI, alt.source)
        assertEquals(200_000L, alt.cost.min)
    }

    @Test fun mileageMismatchIsCritical() {
        val m = MileageCheck.evaluate(118_000.0, 80_000, 2014, 2026)
        assertEquals(Severity.CRITICAL, m.flags.first().severity)
        val low = MileageCheck.evaluate(null, 30_000, 2014, 2026)
        assertTrue(low.flags.any { it.severity == Severity.WATCH })
    }

    @Test fun offlineForecastUsesGenericSchedule() {
        val f = ForecastEngine.forecast(ForecastInput(profile, 118_000, 7_500, false, null, null, emptyMap(), 2026))
        val plugs = f.lines.first { it.key == "spark_plugs" }
        assertEquals(0.9, plugs.probability, 0.01)          // 120.000 km cae dentro de la ventana
        val belt = f.lines.first { it.key == "timing_belt_kit" }
        assertTrue(belt.probability < 0.5)                   // incierto: puede ser cadena
        assertFalse(f.usedCloud)
        assertTrue(f.expectedClp > 0 && f.maxClp >= f.minClp)
    }

    @Test fun cloudForecastDropsBeltForChainAndAddsKnownIssues() {
        val analysis = DiagnosisEngine.analyze(alternatorAnalysis(), 0, 2026)
        val cloud = CloudForecast(
            maintenance = listOf(CloudForecastItem("spark_plugs", "Bujías iridio", 0.9, 45_000, 95_000, "Pauta Hyundai 120.000 km")),
            knownIssues = listOf(CloudForecastItem("other", "Fuga tapa de válvulas", 0.3, 60_000, 120_000, "Común en motor Gamma")),
            timingDrive = "chain", notes = "", sources = emptyList(),
        )
        val f = ForecastEngine.forecast(ForecastInput(profile, 118_000, 7_500, false, analysis, cloud, emptyMap(), 2026))
        assertTrue(f.lines.none { it.key == "timing_belt_kit" })
        assertTrue(f.lines.any { it.category == ForecastCategory.KNOWN_ISSUE })
        assertTrue(f.lines.any { it.category == ForecastCategory.DETECTED && it.key == "alternator" })
        assertEquals(PriceSource.AI, f.lines.first { it.key == "spark_plugs" }.source)
    }

    /** Servidor HTTP mínimo con sockets (las librerías de Android no incluyen com.sun.net.httpserver). */
    private fun serveOnce(server: ServerSocket, handler: (path: String, auth: String?, body: String) -> String) {
        server.accept().use { s ->
            val inp = s.getInputStream()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val c = inp.read()
                if (c < 0) break
                head.append(c.toChar())
            }
            val lines = head.split("\r\n")
            val path = lines.first().split(" ").getOrElse(1) { "/" }
            val headers = lines.drop(1).mapNotNull { l ->
                val i = l.indexOf(':')
                if (i > 0) l.substring(0, i).trim().lowercase() to l.substring(i + 1).trim() else null
            }.toMap()
            val len = headers["content-length"]?.toIntOrNull() ?: 0
            val buf = ByteArray(len)
            var off = 0
            while (off < len) {
                val n = inp.read(buf, off, len - off)
                if (n < 0) break
                off += n
            }
            val reply = handler(path, headers["authorization"], String(buf, 0, off, Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
            val out = s.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${reply.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
            out.write(reply)
            out.flush()
        }
    }

    @Test fun cloudClientTalksToBackend() {
        val bodies = mutableListOf<String>()
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            repeat(2) {
                serveOnce(server) { path, auth, body ->
                    synchronized(bodies) { bodies += body }
                    when {
                        auth != "Bearer anon" -> "{}"
                        path.endsWith("estimate-price") ->
                            """{"prices":[{"key":"alternator","minClp":180000,"maxClp":390000,"source":"ai","confidence":"media","notes":"","sources":["https://a.cl"],"cached":false}],"llmModel":"gemini-2.5-flash"}"""
                        else ->
                            """{"maintenance":[{"key":"spark_plugs","name":"Bujías","probability":0.9,"minClp":40000,"maxClp":90000,"reason":"x"}],"knownIssues":[],"timingDrive":"belt","notes":"","sources":[],"source":"ai","cached":true}"""
                    }
                }
            }
        }
        worker.start()
        try {
            val client = CloudClient("http://127.0.0.1:${server.localPort}", "anon")
            val prices = client.estimatePrices(profile, listOf("alternator"), 2026)
            assertEquals(PriceSource.AI, prices["alternator"]!!.source)
            val first = synchronized(bodies) { bodies.first() }
            assertTrue(first.contains("\"make\":\"Hyundai\"") && first.contains("refMin"))
            val fc = client.forecast(profile, 118_000, 7_500, false)
            assertNotNull(fc)
            assertEquals("belt", fc!!.timingDrive)
            assertFalse(CloudClient("http://evil.example", "anon").enabled)
        } finally {
            worker.join(5_000)
            server.close()
        }
        assertEquals(64, CloudClient.vinHash("KMHCT41BAEU123456").length)
    }
}
