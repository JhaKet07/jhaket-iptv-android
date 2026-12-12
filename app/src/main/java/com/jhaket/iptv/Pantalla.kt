package com.jhaket.iptv

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration

/**
 * ¿La app corre en una tele (Android TV, TV Box, proyector)?
 *
 * Muchos proyectores y TV Box baratos no avisan que son una tele: para Android son un
 * celular grande. Se considera tele si Android lo dice, si el equipo no tiene pantalla
 * táctil, o si la persona lo eligió a mano en Configuración ("Tipo de pantalla").
 */
object Pantalla {
    private const val PREFS = "jhaket"
    private const val CLAVE = "modoPantalla"   // "", "tv" o "celular"

    fun elegido(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(CLAVE, "") ?: ""

    fun elegir(ctx: Context, v: String) {
        val limpio = if (v == "tv" || v == "celular") v else ""
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(CLAVE, limpio).apply()
    }

    /** Lo que dice el equipo solo, sin la elección a mano. */
    fun detectado(ctx: Context): Boolean = try {
        (ctx.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType ==
            Configuration.UI_MODE_TYPE_TELEVISION ||
            ctx.packageManager.hasSystemFeature("android.software.leanback") ||
            !ctx.packageManager.hasSystemFeature("android.hardware.touchscreen")
    } catch (e: Exception) { false }

    fun esTv(ctx: Context): Boolean = when (elegido(ctx)) {
        "tv" -> true
        "celular" -> false
        else -> detectado(ctx)
    }
}
