package com.jhaket.iptv

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Dispositivo nuevo esperando aprobación (sólo le llega al administrador).
 *
 * Cuando un usuario ya usó todos los dispositivos que entran sin aprobación e inicia
 * sesión en otro, el servidor manda este aviso. La notificación trae dos botones:
 * «Aprobar» (le suma un dispositivo más a la cuenta) y «Rechazar». Se resuelve desde la
 * notificación misma, sin abrir la app, con la sesión del administrador.
 */
object AvisoDispositivo {
    private const val URL_ACCION = "https://jhaketiptv.floot.app/_api/ext/action"

    @Suppress("DEPRECATION")
    fun mostrar(ctx: Context, deviceId: String, usuario: String, equipo: String, aprobados: String, limite: String) {
        Avisos.crearCanal(ctx)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !nm.areNotificationsEnabled()) return
        val id = 7000 + (deviceId.hashCode() and 0xFFFF)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
        fun accion(ok: Boolean): PendingIntent {
            val i = Intent(ctx, AccionDispositivo::class.java)
                .setAction(if (ok) "com.jhaket.iptv.DISP_APROBAR" else "com.jhaket.iptv.DISP_RECHAZAR")
                .putExtra("deviceId", deviceId).putExtra("notif", id).putExtra("usuario", usuario)
            return PendingIntent.getBroadcast(ctx, id * 2 + (if (ok) 1 else 0), i, flags)
        }
        val abrir = PendingIntent.getActivity(ctx, id, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags)
        val texto = "$usuario quiere entrar desde $equipo. Ya usa $aprobados de $limite dispositivos sin aprobación."
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(ctx, "avisos")
        else Notification.Builder(ctx).setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL)
        b.setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("📱 Dispositivo nuevo de $usuario")
            .setContentText(texto)
            .setStyle(Notification.BigTextStyle().bigText(texto))
            .setContentIntent(abrir)
            .setAutoCancel(true)
        @Suppress("DEPRECATION")
        b.addAction(0, "Rechazar", accion(false))
        @Suppress("DEPRECATION")
        b.addAction(0, "Aprobar uno más", accion(true))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) b.setColor(0xFFFF5A45.toInt())
        nm.notify(id, b.build())
    }

    fun enviar(ctx: Context, accion: String, deviceId: String): Boolean {
        val sesion = ctx.getSharedPreferences("jhaket", Context.MODE_PRIVATE).getString("token", "") ?: ""
        if (sesion.isEmpty()) return false
        return try {
            val c = URL(URL_ACCION + "?t=" + URLEncoder.encode(sesion, "UTF-8")).openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 15000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "text/plain;charset=UTF-8")
            val cuerpo = JSONObject().put("action", accion).put("id", deviceId).put("durationMs", 0).toString()
            c.outputStream.use { it.write(cuerpo.toByteArray(Charsets.UTF_8)) }
            val ok = c.responseCode == 200
            c.disconnect()
            ok
        } catch (e: Exception) {
            false
        }
    }
}

class AccionDispositivo : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val deviceId = intent.getStringExtra("deviceId").orEmpty()
        val notif = intent.getIntExtra("notif", 0)
        val usuario = intent.getStringExtra("usuario").orEmpty()
        val aprobar = intent.action == "com.jhaket.iptv.DISP_APROBAR"
        if (deviceId.isEmpty()) return
        val app = context.applicationContext
        val pendiente = goAsync()
        Thread {
            try {
                val ok = AvisoDispositivo.enviar(app, if (aprobar) "device.approve" else "device.reject", deviceId)
                val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(notif)
                Avisos.mostrar(app, notif, if (!ok) "No se pudo responder" else if (aprobar) "✅ Dispositivo aprobado" else "⛔ Dispositivo rechazado",
                    if (!ok) "Abrí JhaKet y resolvelo desde Usuarios." else if (aprobar) "$usuario ya puede entrar desde ese dispositivo." else "$usuario no puede entrar desde ese dispositivo.")
            } finally {
                pendiente.finish()
            }
        }.start()
    }
}
