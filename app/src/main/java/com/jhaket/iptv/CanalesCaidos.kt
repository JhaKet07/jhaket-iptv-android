package com.jhaket.iptv

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Aviso de canales caídos (sólo el administrador).
 *
 * La página le pasa a la app la lista de canales en vivo. Cada 6 horas, aunque la app esté
 * cerrada, el teléfono prueba cada canal directamente (no pasa por el servidor de JhaKet,
 * así que no gasta Floot) y, si alguno falla dos revisiones seguidas, avisa con una
 * notificación. Con dos fallas seguidas se evitan avisos por un corte de un momento.
 */
object CanalesCaidos {
    private const val PREFS = "jhaket-canales"
    private const val TRABAJO = "canales-caidos"
    private const val MAX = 400
    private const val ID_AVISO = 4720

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Guarda la lista ("" apaga la revisión) y programa o cancela el trabajo. */
    fun guardar(ctx: Context, json: String) {
        val wm = WorkManager.getInstance(ctx)
        val lista = try { JSONObject(json).optJSONArray("lista") } catch (e: Exception) { null }
        if (lista == null || lista.length() == 0) {
            prefs(ctx).edit().remove("lista").remove("fallas").remove("caidos").apply()
            wm.cancelUniqueWork(TRABAJO)
            return
        }
        val limpia = JSONArray()
        val vistos = HashSet<String>()
        for (i in 0 until lista.length()) {
            val o = lista.optJSONObject(i) ?: continue
            val u = o.optString("u")
            if (!(u.startsWith("http://") || u.startsWith("https://")) || !vistos.add(u)) continue
            limpia.put(JSONObject().put("n", o.optString("n", "Canal")).put("u", u))
            if (limpia.length() >= MAX) break
        }
        prefs(ctx).edit().putString("lista", limpia.toString()).apply()
        val red = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()
        val cada6h = PeriodicWorkRequestBuilder<RevisarCanales>(6, TimeUnit.HOURS)
            .setConstraints(red)
            .setInitialDelay(30, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(TRABAJO, ExistingPeriodicWorkPolicy.KEEP, cada6h)
    }

    /** Lo último que encontró: {"at": milisegundos, "caidos": [{"n","u"}]}. */
    fun estado(ctx: Context): String = prefs(ctx).getString("caidos", null) ?: "{\"at\":0,\"caidos\":[]}"

    /** ¿Responde el canal? Se piden sólo los primeros bytes. */
    private fun responde(u: String): Boolean {
        var url = u
        repeat(5) {
            val c = try { URL(url).openConnection() as HttpURLConnection } catch (e: Exception) { return false }
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 10000
                c.readTimeout = 10000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) JhaKet")
                c.setRequestProperty("Range", "bytes=0-2047")
                val code = c.responseCode
                if (code in 300..399) {
                    val sig = c.getHeaderField("Location") ?: return false
                    url = URL(URL(url), sig).toString()
                    return@repeat
                }
                if (code !in 200..299) return false
                try { c.inputStream.use { it.read(ByteArray(512)) } } catch (e: Exception) { }
                return true
            } catch (e: Exception) {
                return false
            } finally {
                c.disconnect()
            }
        }
        return false
    }

    fun revisar(ctx: Context) {
        val p = prefs(ctx)
        val lista = try { JSONArray(p.getString("lista", "[]")) } catch (e: Exception) { JSONArray() }
        if (lista.length() == 0) return
        val fallas = try { JSONObject(p.getString("fallas", "{}")) } catch (e: Exception) { JSONObject() }

        val pool = Executors.newFixedThreadPool(6)
        val tareas = (0 until lista.length()).map { i ->
            val o = lista.getJSONObject(i)
            pool.submit(Callable { Triple(o.optString("n"), o.optString("u"), responde(o.optString("u"))) })
        }
        val res = tareas.mapNotNull { try { it.get(30, TimeUnit.SECONDS) } catch (e: Exception) { null } }
        pool.shutdownNow()
        // Sin respuesta de ninguno: seguramente es la conexión del teléfono, no los canales.
        if (res.isEmpty() || res.none { it.third }) return

        val nuevas = JSONObject()
        val caidos = JSONArray()
        val recienCaidos = ArrayList<String>()
        for ((n, u, ok) in res) {
            if (ok) continue
            val antes = fallas.optInt(u, 0)
            val ahora = antes + 1
            nuevas.put(u, ahora)
            if (ahora >= 2) {
                caidos.put(JSONObject().put("n", n).put("u", u))
                if (antes == 1) recienCaidos.add(n)
            }
        }
        p.edit()
            .putString("fallas", nuevas.toString())
            .putString("caidos", JSONObject().put("at", System.currentTimeMillis()).put("caidos", caidos).toString())
            .apply()

        if (recienCaidos.isNotEmpty()) {
            val nombres = recienCaidos.distinct()
            val titulo = if (nombres.size == 1) "Se cayó un canal" else "Se cayeron ${nombres.size} canales"
            val texto = nombres.take(12).joinToString(", ") + (if (nombres.size > 12) " y ${nombres.size - 12} más" else "") +
                ". Abrí JhaKet → Revisar enlaces para verlos."
            Avisos.mostrar(ctx, ID_AVISO, titulo, texto)
        }
    }
}

class RevisarCanales(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result = try {
        CanalesCaidos.revisar(applicationContext)
        Result.success()
    } catch (e: Exception) {
        Result.success()
    }
}
