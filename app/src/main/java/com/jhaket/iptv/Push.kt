package com.jhaket.iptv

import android.content.Context
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Avisos al instante con Firebase Cloud Messaging.
 *
 * El teléfono le pasa al servidor de JhaKet su código de Firebase. Cuando hay un aviso
 * nuevo (del administrador, un pedido respondido, un partido marcado con la campanita
 * que está por empezar), el servidor manda un mensaje corto de "despertar" y la app busca
 * sus avisos en ese momento (Avisos.revisar), aunque esté cerrada. La revisión periódica
 * sigue, pero más espaciada, sólo como respaldo.
 */
object Push {
    private const val URL_ACCION = "https://jhaketiptv.floot.app/_api/ext/action"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("jhaket", Context.MODE_PRIVATE)

    fun activo(ctx: Context): Boolean = !prefs(ctx).getString("fcmEnviado", null).isNullOrEmpty()

    /** Pide el código de Firebase y lo manda al servidor (si hay sesión). */
    fun iniciar(ctx: Context) {
        val app = ctx.applicationContext
        try {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { t ->
                if (!t.isNullOrEmpty()) registrar(app, t)
            }
        } catch (e: Exception) {
            /* Sin Firebase: siguen los avisos por revisión periódica */
        }
    }

    fun registrar(ctx: Context, fcm: String) {
        val app = ctx.applicationContext
        val p = prefs(app)
        p.edit().putString("fcm", fcm).apply()
        val sesion = p.getString("token", "") ?: ""
        if (sesion.isEmpty()) return
        // Ya enviado con esta misma sesión: nada que hacer.
        if (p.getString("fcmEnviado", null) == "$sesion|$fcm") return
        Thread {
            try {
                val c = URL(URL_ACCION + "?t=" + URLEncoder.encode(sesion, "UTF-8")).openConnection() as HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 15000
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "text/plain;charset=UTF-8")
                val cuerpo = JSONObject().put("action", "push.register").put("token", fcm).toString()
                c.outputStream.use { it.write(cuerpo.toByteArray(Charsets.UTF_8)) }
                if (c.responseCode == 200) {
                    p.edit().putString("fcmEnviado", "$sesion|$fcm").apply()
                    // Con Firebase andando, la revisión periódica pasa a ser cada 3 horas.
                    Avisos.programar(app)
                }
                c.disconnect()
            } catch (e: Exception) {
                /* se reintenta en la próxima apertura */
            }
        }.start()
    }
}

class ServicioPush : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        prefsBorrarEnviado()
        Push.registrar(applicationContext, token)
    }

    private fun prefsBorrarEnviado() {
        applicationContext.getSharedPreferences("jhaket", Context.MODE_PRIVATE).edit().remove("fcmEnviado").apply()
    }

    /** Llega en un hilo aparte: se buscan los avisos nuevos y se muestran. */
    override fun onMessageReceived(message: RemoteMessage) {
        // Modo acompañante: una orden del celular vinculado.
        if (message.data["tipo"] == "control") {
            Acompanante.ejecutar(applicationContext, message.data["cmd"].orEmpty(), message.data["arg"].orEmpty(), message.data["titulo"].orEmpty())
            return
        }
        // Dispositivo nuevo esperando aprobación (al administrador): botones Aprobar / Rechazar.
        if (message.data["tipo"] == "dispositivo") {
            AvisoDispositivo.mostrar(applicationContext, message.data["deviceId"].orEmpty(), message.data["usuario"].orEmpty(),
                message.data["equipo"].orEmpty(), message.data["aprobados"].orEmpty(), message.data["limite"].orEmpty())
            return
        }
        // Partidos de la campanita que están por empezar: "id|fecha|tz", separados por ";".
        val partidos = message.data["partidos"].orEmpty()
        for (p in partidos.split(";")) {
            val x = p.split("|")
            if (x.size >= 3 && x[0].isNotEmpty()) PartidoEnVivo.seguir(applicationContext, x[0], x[1], x[2])
        }
        try {
            Avisos.revisar(applicationContext)
        } catch (e: Exception) {
            Avisos.revisarYa(applicationContext)
        }
    }
}
