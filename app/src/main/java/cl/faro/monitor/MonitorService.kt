package cl.faro.monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import cl.faro.MainActivity
import cl.faro.R
import cl.faro.obd.BleTransport
import cl.faro.obd.ClassicSppTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Servicio en primer plano: mantiene la conexión con el adaptador mientras se maneja,
 * aunque la app quede en segundo plano. Muestra la salud del auto en la notificación.
 */
class MonitorService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var seenActive = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            MonitorManager.stop()
            stopSelfCompat()
            return START_NOT_STICKY
        }
        val address = intent?.getStringExtra(EXTRA_ADDRESS)
        if (address == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        val notification = buildNotification("Conectando con el adaptador…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        MonitorManager.init(applicationContext)
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            stopSelfCompat()
            return START_NOT_STICKY
        }
        val device = adapter.getRemoteDevice(address)
        val transport = if (intent.getBooleanExtra(EXTRA_BLE, false)) BleTransport(applicationContext, device)
        else ClassicSppTransport(device)
        seenActive = false
        MonitorManager.start(transport)
        observe()
        return START_NOT_STICKY
    }

    private fun observe() {
        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
        scope.launch {
            MonitorManager.state
                .map { Triple(it.phase, it.analysis?.health?.score, it.message) }
                .distinctUntilChanged()
                .collect { (phase, score, message) ->
                    when (phase) {
                        Phase.CONNECTING, Phase.MONITORING -> {
                            seenActive = true
                            val text = if (phase == Phase.MONITORING && score != null) "Salud del auto: $score/100 · monitoreando" else message
                            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(text))
                        }
                        Phase.IDLE, Phase.ERROR -> if (seenActive) stopSelfCompat()
                    }
                }
        }
    }

    private fun stopSelfCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Monitoreo del vehículo", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Estado de la conexión con el escáner OBD2"
            },
        )
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MonitorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_car)
            .setContentTitle("Faro")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Detener", stop)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "monitor"
        private const val NOTIFICATION_ID = 42
        private const val ACTION_STOP = "cl.faro.STOP"
        private const val EXTRA_ADDRESS = "address"
        private const val EXTRA_BLE = "ble"

        fun startDevice(context: Context, address: String, ble: Boolean) {
            val i = Intent(context, MonitorService::class.java)
                .putExtra(EXTRA_ADDRESS, address)
                .putExtra(EXTRA_BLE, ble)
            ContextCompat.startForegroundService(context, i)
        }

        fun stop(context: Context) {
            MonitorManager.stop()
            context.stopService(Intent(context, MonitorService::class.java))
        }
    }
}
