package com.jhaket.iptv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.RemoteViews
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * Tarjeta del partido en vivo en la barra de notificaciones.
 *
 * Se activa sola cuando arranca un partido marcado con la campanita (el servidor lo avisa
 * por Firebase) o a mano, con "Seguir en la barra" en la tarjeta del partido. Mientras
 * dura, una notificación fija muestra escudos, resultado y minuto, y se actualiza cada
 * minuto preguntándole al servidor de JhaKet (ext/matches). Al terminar queda el
 * resultado final y el servicio se apaga solo.
 */
class PartidoEnVivo : Service() {

    data class Seguido(val id: String, val fecha: String, val tz: String, val desde: Long = System.currentTimeMillis())

    companion object {
        private const val CANAL = "partidos"
        private const val URL_PARTIDOS = "https://jhaketiptv.floot.app/_api/ext/matches"
        private const val ACCION_SEGUIR = "com.jhaket.iptv.SEGUIR_PARTIDO"
        private const val ACCION_DEJAR = "com.jhaket.iptv.DEJAR_PARTIDO"
        private const val MAX_MS = 5L * 3600_000   // nunca más de 5 horas por partido

        fun seguir(ctx: Context, id: String, fecha: String, tz: String) {
            val i = Intent(ctx, PartidoEnVivo::class.java).setAction(ACCION_SEGUIR)
                .putExtra("id", id).putExtra("fecha", fecha).putExtra("tz", tz)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (e: Exception) { /* Android no dejó arrancarlo desde segundo plano */ }
        }

        fun notifId(id: String) = 50_000 + (id.hashCode() and 0x7fff)
    }

    private val seguidos = ConcurrentHashMap<String, Seguido>()
    private val escudos = ConcurrentHashMap<String, Bitmap>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var corriendo = false
    private var primerPlanoDe: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private fun crearCanal() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val c = NotificationChannel(CANAL, "Partidos en vivo", NotificationManager.IMPORTANCE_LOW)
            c.description = "Resultado y minuto de los partidos que seguís"
            c.setShowBadge(false)
            nm.createNotificationChannel(c)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        crearCanal()
        val id = intent?.getStringExtra("id").orEmpty()
        when (intent?.action) {
            ACCION_DEJAR -> {
                seguidos.remove(id)
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(notifId(id))
                if (primerPlanoDe == id) primerPlanoDe = null
                if (seguidos.isEmpty()) { pararTodo(); return START_NOT_STICKY }
                reasignarPrimerPlano()
            }
            else -> if (id.isNotEmpty()) {
                val s = Seguido(id, intent?.getStringExtra("fecha").orEmpty(), intent?.getStringExtra("tz").orEmpty().ifEmpty { TimeZone.getDefault().id })
                seguidos[id] = s
                val provisoria = construir(id, null)
                if (primerPlanoDe == null) ponerEnPrimerPlano(id, provisoria)
                else (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(notifId(id), provisoria)
            }
        }
        if (seguidos.isEmpty()) { pararTodo(); return START_NOT_STICKY }
        if (!corriendo) { corriendo = true; Thread { bucle() }.start() }
        return START_NOT_STICKY
    }

    private fun ponerEnPrimerPlano(id: String, n: Notification) {
        primerPlanoDe = id
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(notifId(id), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else startForeground(notifId(id), n)
        } catch (e: Exception) {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(notifId(id), n)
        }
    }

    private fun reasignarPrimerPlano() {
        val otro = seguidos.keys.firstOrNull() ?: return
        ponerEnPrimerPlano(otro, construir(otro, ultimo[otro]))
    }

    private fun pararTodo() {
        corriendo = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_DETACH) else @Suppress("DEPRECATION") stopForeground(false)
        } catch (e: Exception) {}
        stopSelf()
    }

    private val ultimo = ConcurrentHashMap<String, JSONObject>()

    private fun bucle() {
        while (corriendo && seguidos.isNotEmpty()) {
            var hayEnJuego = false
            // Una consulta por día pedido (casi siempre es uno solo).
            for ((_, grupo) in seguidos.values.groupBy { it.fecha + "|" + it.tz }) {
                val lista = try { pedir(grupo[0].fecha, grupo[0].tz) } catch (e: Exception) { null } ?: continue
                for (s in grupo) {
                    val m = lista[s.id] ?: continue
                    ultimo[s.id] = m
                    val st = m.optString("status")
                    val terminado = st in setOf("FT", "AET", "PEN", "CANC", "ABD", "AWD", "PST") ||
                        System.currentTimeMillis() - s.desde > MAX_MS
                    if (st in setOf("1H", "2H", "HT", "ET", "BT", "P", "LIVE", "INT", "SUSP")) hayEnJuego = true
                    val n = construir(s.id, m, terminado)
                    main.post {
                        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                        if (terminado) {
                            seguidos.remove(s.id)
                            if (primerPlanoDe == s.id) {
                                primerPlanoDe = null
                                if (seguidos.isEmpty()) pararTodo() else reasignarPrimerPlano()
                            }
                            nm.notify(notifId(s.id), n)   // queda el resultado final, se puede deslizar
                        } else nm.notify(notifId(s.id), n)
                    }
                }
            }
            // En juego: cada minuto. Antes de empezar: cada 2 minutos.
            try { Thread.sleep(if (hayEnJuego) 60_000L else 120_000L) } catch (e: InterruptedException) { break }
        }
        main.post { if (seguidos.isEmpty()) pararTodo() }
        corriendo = false
    }

    private fun pedir(fecha: String, tz: String): Map<String, JSONObject>? {
        val token = getSharedPreferences("jhaket", Context.MODE_PRIVATE).getString("token", "") ?: ""
        if (token.isEmpty()) return null
        val u = URL_PARTIDOS + "?t=" + URLEncoder.encode(token, "UTF-8") + "&tz=" + URLEncoder.encode(tz, "UTF-8") +
            (if (fecha.isNotEmpty()) "&date=" + URLEncoder.encode(fecha, "UTF-8") else "")
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 20000
        try {
            if (c.responseCode != 200) return null
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val arr = j.optJSONArray("matches") ?: return emptyMap()
            val out = HashMap<String, JSONObject>()
            for (i in 0 until arr.length()) { val m = arr.getJSONObject(i); out[m.optString("id")] = m }
            return out
        } finally { c.disconnect() }
    }

    private fun escudo(url: String): Bitmap? {
        if (url.isEmpty() || !url.startsWith("http")) return null
        escudos[url]?.let { return it }
        // En el hilo principal no se descarga nada (Android lo prohíbe): sólo lo ya guardado.
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 10000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 JhaKet")
            val b = c.inputStream.use { BitmapFactory.decodeStream(it) }
            c.disconnect()
            if (b != null) {
                val lado = 128
                val k = lado.toFloat() / maxOf(b.width, b.height)
                val r = if (k < 1f) Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true) else b
                escudos[url] = r
                r
            } else null
        } catch (e: Exception) { null }
    }

    private fun horaDe(iso: String): String = try {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        val d = f.parse(iso.take(19))
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(d!!)
    } catch (e: Exception) { "" }

    private fun textoEstado(m: JSONObject): String {
        val st = m.optString("status")
        val min = if (m.isNull("elapsed")) 0 else m.optInt("elapsed", 0)
        return when (st) {
            "NS", "" -> "Empieza " + horaDe(m.optString("start"))
            "1H", "2H", "ET" -> if (min > 0) "$min'" else if (st == "ET") "Alargue" else "En vivo"
            "HT" -> "Entretiempo"
            "BT" -> "Descanso"
            "P" -> "Penales"
            "LIVE", "INT" -> "En vivo"
            "SUSP" -> "Suspendido"
            "FT" -> "Final"
            "AET" -> "Final (alargue)"
            "PEN" -> "Final (penales)"
            "PST" -> "Postergado"
            "CANC" -> "Cancelado"
            else -> st
        }
    }

    private fun construir(id: String, m: JSONObject?, terminado: Boolean = false): Notification {
        val local = m?.optString("home").orEmpty()
        val visita = m?.optString("away").orEmpty()
        val gl = if (m == null || m.isNull("homeGoals")) "" else m.optInt("homeGoals").toString()
        val gv = if (m == null || m.isNull("awayGoals")) "" else m.optInt("awayGoals").toString()
        val resultado = if (gl.isNotEmpty() && gv.isNotEmpty()) "$gl - $gv" else "vs"
        val estado = if (m == null) "Buscando el partido…" else textoEstado(m)
        val liga = listOf(m?.optString("competition").orEmpty(), m?.optString("phase").orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
        val titulo = if (m == null) "Partido en vivo" else if (visita.isNotEmpty()) "$local $resultado $visita" else local

        val abrir = PendingIntent.getActivity(this, notifId(id),
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val dejar = PendingIntent.getService(this, notifId(id) + 1,
            Intent(this, PartidoEnVivo::class.java).setAction(ACCION_DEJAR).putExtra("id", id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CANAL)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        b.setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(titulo)
            .setContentText(if (liga.isNotEmpty()) "$estado · $liga" else estado)
            .setContentIntent(abrir)
            .setOnlyAlertOnce(true)
            .setOngoing(!terminado)
            .setAutoCancel(terminado)
            .setShowWhen(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) b.setColor(0xFFFF5A45.toInt())
        if (!terminado) {
            @Suppress("DEPRECATION")
            b.addAction(Notification.Action.Builder(0, "Dejar de seguir", dejar).build())
        }

        if (m != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val rv = RemoteViews(packageName, R.layout.tarjeta_partido)
            rv.setTextViewText(R.id.tp_liga, liga)
            rv.setTextViewText(R.id.tp_local, local)
            rv.setTextViewText(R.id.tp_visita, visita)
            rv.setTextViewText(R.id.tp_resultado, resultado)
            rv.setTextViewText(R.id.tp_estado, estado)
            escudo(m.optString("homeBadge"))?.let { rv.setImageViewBitmap(R.id.tp_esc_local, it) }
            escudo(m.optString("awayBadge"))?.let { rv.setImageViewBitmap(R.id.tp_esc_visita, it) }
            b.setCustomContentView(rv).setCustomBigContentView(rv).setStyle(Notification.DecoratedCustomViewStyle())
        }
        return b.build()
    }

    override fun onDestroy() {
        corriendo = false
        super.onDestroy()
    }
}
