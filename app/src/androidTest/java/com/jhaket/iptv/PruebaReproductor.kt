package com.jhaket.iptv

import android.content.Intent
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Prueba real del reproductor nativo: abre PlayerActivity con streams de prueba públicos
 * (una película HLS y un canal en vivo HLS), espera y lee el estado de ExoPlayer.
 * Falla si el video no avanza. Mientras corre se graba la pantalla del emulador.
 */
@RunWith(AndroidJUnit4::class)
class PruebaReproductor {

    private fun abrir(url: String, nombre: String, vivo: Boolean): ActivityScenario<PlayerActivity> {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val datos = JSONObject()
            .put("items", JSONArray().put(JSONObject().put("u", url).put("n", nombre).put("live", vivo)))
            .put("index", 0)
        val i = Intent(ctx, PlayerActivity::class.java).putExtra("datos", datos.toString())
        return ActivityScenario.launch(i)
    }

    private fun leer(sc: ActivityScenario<PlayerActivity>, etiqueta: String): Long {
        var pos = -1L
        sc.onActivity { a ->
            val f = a.javaClass.getDeclaredField("exo"); f.isAccessible = true
            val p = f.get(a) as ExoPlayer?
            val fmt = p?.videoFormat
            pos = p?.currentPosition ?: -1L
            Log.i("JKPRUEBA", "$etiqueta motor=" + (if (p != null) "EXO" else "VLC/ninguno") +
                " reproduciendo=${p?.isPlaying} estado=${p?.playbackState} posicion_ms=$pos" +
                " video=${fmt?.width}x${fmt?.height} codec=${fmt?.sampleMimeType} bitrate=${fmt?.bitrate}" +
                " cuadros_perdidos=${p?.videoDecoderCounters?.droppedBufferCount}")
        }
        return pos
    }

    private fun probar(url: String, nombre: String, vivo: Boolean) {
        abrir(url, nombre, vivo).use { sc ->
            Thread.sleep(15_000)
            val p1 = leer(sc, "$nombre a los 15 s:")
            Thread.sleep(20_000)
            val p2 = leer(sc, "$nombre a los 35 s:")
            Log.i("JKPRUEBA", "$nombre avanzó ${p2 - p1} ms en 20 s")
            assertTrue("$nombre: el video no avanzó ($p1 → $p2)", p2 - p1 > 10_000)
        }
    }

    @Test fun a_pelicula_hls() = probar("https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8", "Película de prueba (HLS)", false)

    @Test fun b_canal_en_vivo_hls() = probar("https://cph-p2p-msl.akamaized.net/hls/live/2000341/test/master.m3u8", "Canal en vivo de prueba (HLS)", true)
}
