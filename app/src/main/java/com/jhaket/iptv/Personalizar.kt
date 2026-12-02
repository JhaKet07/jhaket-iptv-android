package com.jhaket.iptv

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Personalizar JhaKet: lo que necesita la parte nativa.
 *
 * - Ícono de la app: cada ícono es un "alias" de la pantalla principal; se deja
 *   habilitado sólo el elegido. El lanzador del teléfono puede tardar unos segundos en
 *   mostrar el ícono nuevo.
 * - Tamaño de letra: el zoom de texto de la página (90 % a 130 %).
 */
object Personalizar {
    private const val PREFS = "jhaket"

    val ICONOS = linkedMapOf(
        "clasico" to "com.jhaket.iptv.IconoClasico",
        "degradado" to "com.jhaket.iptv.IconoDegradado",
        "oscuro" to "com.jhaket.iptv.IconoOscuro",
        "claro" to "com.jhaket.iptv.IconoClaro",
    )

    fun iconoActual(ctx: Context): String {
        val pm = ctx.packageManager
        for ((n, clase) in ICONOS) {
            val estado = pm.getComponentEnabledSetting(ComponentName(ctx, clase))
            val habilitado = estado == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                (estado == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && n == "clasico")
            if (habilitado) return n
        }
        return "clasico"
    }

    fun elegirIcono(ctx: Context, nombre: String) {
        if (!ICONOS.containsKey(nombre) || nombre == iconoActual(ctx)) return
        val pm = ctx.packageManager
        // Primero se habilita el nuevo y después se apagan los otros: nunca queda sin ícono.
        pm.setComponentEnabledSetting(ComponentName(ctx, ICONOS[nombre]!!),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        for ((n, clase) in ICONOS) {
            if (n == nombre) continue
            pm.setComponentEnabledSetting(ComponentName(ctx, clase),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        }
    }

    fun letra(ctx: Context): Int = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("letra", 100)

    fun guardarLetra(ctx: Context, pct: Int): Int {
        val v = pct.coerceIn(85, 140)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("letra", v).apply()
        return v
    }
}
