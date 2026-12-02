package com.jhaket.iptv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/**
 * Modo acompañante: la tele recibe las órdenes que manda el celular vinculado.
 *
 * Llegan por Firebase (tipo "control"). "Ver esto" abre el contenido en JhaKet; pausa,
 * anterior/siguiente y cerrar van al reproductor que esté abierto; el volumen se maneja
 * directo con el del televisor.
 */
object Acompanante {
    const val ACCION = "com.jhaket.iptv.CONTROL"

    fun ejecutar(ctx: Context, cmd: String, arg: String, titulo: String) {
        val app = ctx.applicationContext
        when (cmd) {
            "vinculado" -> aviso(app, "Celular vinculado" + if (arg.isNotEmpty()) ": $arg" else "")
            "vol+", "vol-", "silencio" -> {
                val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val dir = when (cmd) {
                    "vol+" -> AudioManager.ADJUST_RAISE
                    "vol-" -> AudioManager.ADJUST_LOWER
                    else -> AudioManager.ADJUST_TOGGLE_MUTE
                }
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
            }
            "abrir" -> abrir(app, arg, titulo)
            else -> app.sendBroadcast(Intent(ACCION).setPackage(app.packageName).putExtra("cmd", cmd))
        }
    }

    private fun abrir(app: Context, url: String, titulo: String) {
        if (url.isEmpty()) return
        val i = Intent(Intent.ACTION_VIEW, InicioTv.uriAbrir(url), app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            app.startActivity(i)
        } catch (e: Exception) {
            // Android no deja abrir pantallas desde segundo plano: queda un aviso para tocar.
            canal(app)
            val pi = PendingIntent.getActivity(app, 7301, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(app, "acompanante")
            else @Suppress("DEPRECATION") Notification.Builder(app)
            b.setSmallIcon(R.drawable.ic_notif).setContentTitle("Enviado desde el celular")
                .setContentText(if (titulo.isNotEmpty()) "Tocá para ver $titulo" else "Tocá para verlo")
                .setContentIntent(pi).setAutoCancel(true)
            (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(7301, b.build())
        }
    }

    private fun canal(app: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            app.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel("acompanante", "Modo acompañante", NotificationManager.IMPORTANCE_HIGH))
        }
    }

    private fun aviso(app: Context, t: String) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(app, t, Toast.LENGTH_LONG).show() }
    }
}
