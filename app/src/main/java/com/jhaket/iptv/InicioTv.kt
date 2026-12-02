package com.jhaket.iptv

import android.annotation.SuppressLint
import android.app.UiModeManager
import android.content.ContentUris
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fila "Continuar viendo" de la pantalla de inicio de Android TV / Google TV.
 *
 * La página le pasa a la app la lista de películas y series empezadas (con póster,
 * minuto y duración) y acá se publican en la fila "Seguir mirando" del televisor. Al
 * elegir una desde el inicio, se abre JhaKet y arranca ese contenido donde quedó.
 */
object InicioTv {
    private const val PREFS = "jhaket_inicio_tv"

    fun esTv(ctx: Context): Boolean = try {
        (ctx.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            ctx.packageManager.hasSystemFeature("android.software.leanback")
    } catch (e: Exception) { false }

    fun uriAbrir(url: String): Uri = Uri.parse("jhaket://abrir").buildUpon().appendQueryParameter("u", url).build()

    @SuppressLint("RestrictedApi")
    fun publicar(ctx: Context, json: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !esTv(ctx)) return
        val app = ctx.applicationContext
        Thread {
            try {
                val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val guardados = JSONObject(p.getString("ids", "{}") ?: "{}")   // url → id del programa
                val nuevos = JSONObject()
                val arr = JSONArray(json)
                val cr = app.contentResolver
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val url = o.optString("u")
                    if (url.isEmpty()) continue
                    val serie = o.optString("tipo") == "series"
                    val b = WatchNextProgram.Builder()
                        .setType(if (serie) TvContractCompat.PreviewPrograms.TYPE_TV_EPISODE else TvContractCompat.PreviewPrograms.TYPE_MOVIE)
                        .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                        .setLastEngagementTimeUtcMillis(o.optLong("at", System.currentTimeMillis()))
                        .setTitle(o.optString("t"))
                        .setInternalProviderId(url)
                        .setIntentUri(uriAbrir(url))
                    val desc = o.optString("d")
                    if (desc.isNotEmpty()) b.setDescription(desc)
                    val img = o.optString("img")
                    if (img.startsWith("http")) {
                        b.setPosterArtUri(Uri.parse(img))
                        b.setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_MOVIE_POSTER)
                    }
                    val dur = o.optLong("dur", 0)
                    if (dur > 0) {
                        b.setDurationMillis(dur.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                        b.setLastPlaybackPositionMillis(o.optLong("pos", 0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    }
                    val valores = b.build().toContentValues()
                    val viejo = guardados.optLong(url, -1)
                    var id = -1L
                    if (viejo > 0) {
                        val n = try { cr.update(TvContractCompat.buildWatchNextProgramUri(viejo), valores, null, null) } catch (e: Exception) { 0 }
                        if (n > 0) id = viejo
                    }
                    if (id < 0) {
                        val uri = try { cr.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, valores) } catch (e: Exception) { null }
                        if (uri != null) id = ContentUris.parseId(uri)
                    }
                    if (id > 0) nuevos.put(url, id)
                }
                // Lo que ya no está en "Continuar viendo" se saca del inicio.
                val it = guardados.keys()
                while (it.hasNext()) {
                    val url = it.next()
                    if (!nuevos.has(url)) {
                        try { cr.delete(TvContractCompat.buildWatchNextProgramUri(guardados.getLong(url)), null, null) } catch (e: Exception) {}
                    }
                }
                p.edit().putString("ids", nuevos.toString()).apply()
            } catch (e: Exception) {
                /* sin fila en el inicio: no pasa nada */
            }
        }.start()
    }
}
