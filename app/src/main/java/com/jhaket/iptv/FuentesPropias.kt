package com.jhaket.iptv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Resolutor de fuentes PROPIAS de JhaKet, por identificador.
 *
 * La pantalla pide:
 *   AndroidApp.buscarFuentes('{"requestId":"r1","sourceKey":"curso-01","itemId":"","type":"movie"}')
 * y recibe siempre, en el hilo principal:
 *   window.jkRecibirFuentes({ requestId, ok, candidatos:[{url,label,kind,priority}], error? })
 *
 * De dónde salen las fuentes: de un catálogo propio guardado en el teléfono, que carga
 * el administrador (o la pantalla) con AndroidApp.setCatalogoPropio(json). Formato:
 *   { "curso-01": [ { "url":"https://…/curso01.m3u8", "label":"HD", "kind":"stream", "priority":0 },
 *                   { "url":"https://…/curso01-sd.m3u8", "label":"SD", "kind":"stream", "priority":1 } ],
 *     "evento-15": [ { "url":"https://mi-pagina.com/evento15", "label":"Página", "kind":"page" } ] }
 * No busca nada en internet ni consulta servidores: solo traduce un identificador tuyo a sus enlaces.
 */
class FuentesPropias(context: Context, private val webView: WebView) {

    private companion object {
        const val PREFS = "jhaket-fuentes-propias"
        const val CLAVE_CATALOGO = "catalogo"
        const val TIEMPO_MS = 8_000L
        const val MAX_CANDIDATOS = 10
        const val MAX_CATALOGO = 500_000            // tamaño máximo del JSON guardado
        val ID_VALIDO = Regex("^[A-Za-z0-9_.:-]{1,128}$")
    }

    private val app = context.applicationContext
    private val principal = Handler(Looper.getMainLooper())
    /** Hilos de fondo: uno vigila el tiempo límite y otro resuelve (crecen según haga falta
        y se liberan solos; dos pedidos a la vez no se traban entre sí). */
    private val hilos: ExecutorService = Executors.newCachedThreadPool()
    @Volatile private var cerrado = false

    // ============================================================
    // Puente (lo llama la pantalla)
    // ============================================================

    @JavascriptInterface
    fun buscarFuentes(payloadJson: String) {
        val pedido = try { JSONObject(payloadJson) } catch (e: Exception) { JSONObject() }
        val requestId = pedido.optString("requestId", "").take(64)
        if (cerrado) return
        try {
            hilos.execute {
                val tarea = hilos.submit<JSONArray> { resolverCandidatos(pedido) }
                try {
                    val candidatos = tarea.get(TIEMPO_MS, TimeUnit.MILLISECONDS)
                    devolver(requestId, candidatos, if (candidatos.length() == 0) "sin-fuentes" else null)
                } catch (e: TimeoutException) {
                    tarea.cancel(true)
                    devolver(requestId, JSONArray(), "tiempo")
                } catch (e: Exception) {
                    devolver(requestId, JSONArray(), "error")
                }
            }
        } catch (e: Exception) {
            // El ejecutor ya se cerró (la actividad se está destruyendo): se avisa igual.
            devolver(requestId, JSONArray(), "cerrado")
        }
    }

    /** Guarda el catálogo propio (identificador → fuentes). "" lo borra. */
    @JavascriptInterface
    fun setCatalogoPropio(json: String) {
        val limpio = json.trim()
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (limpio.isEmpty()) { p.remove(CLAVE_CATALOGO).apply(); return }
        if (limpio.length > MAX_CATALOGO) return
        try { JSONObject(limpio) } catch (e: Exception) { return }    // solo JSON válido
        p.putString(CLAVE_CATALOGO, limpio).apply()
    }

    // ============================================================
    // Resolución (hilo en segundo plano)
    // ============================================================

    /**
     * Traduce sourceKey (o itemId) a sus fuentes, según el catálogo propio.
     * Devuelve un JSONArray de { url, label, kind: "stream" | "page", priority }, ordenado.
     *  - "stream": enlace directo al video (va al reproductor nativo).
     *  - "page":   página propia con su reproductor (la abre el detector o la vista de página).
     */
    private fun resolverCandidatos(peticion: JSONObject): JSONArray {
        val clave = peticion.optString("sourceKey", "").trim()
            .ifEmpty { peticion.optString("itemId", "").trim() }
        if (!ID_VALIDO.matches(clave)) return JSONArray()

        val texto = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(CLAVE_CATALOGO, null)
            ?: return JSONArray()
        val catalogo = try { JSONObject(texto) } catch (e: Exception) { return JSONArray() }
        val crudas = catalogo.optJSONArray(clave) ?: return JSONArray()

        val lista = ArrayList<JSONObject>()
        for (i in 0 until crudas.length()) {
            val o = crudas.optJSONObject(i) ?: continue
            val url = o.optString("url", "").trim()
            if (!(url.startsWith("https://") || url.startsWith("http://"))) continue
            lista.add(JSONObject()
                .put("url", url)
                .put("label", o.optString("label", "Fuente ${i + 1}").take(80))
                .put("kind", if (o.optString("kind") == "page") "page" else "stream")
                .put("priority", o.optInt("priority", i)))
            if (lista.size >= MAX_CANDIDATOS) break
        }
        lista.sortBy { it.optInt("priority") }
        return JSONArray().apply { lista.forEach { put(it) } }
    }

    // ============================================================
    // Respuesta a la pantalla (hilo principal)
    // ============================================================

    private fun devolver(requestId: String, candidatos: JSONArray, error: String?) {
        val payload = JSONObject()
            .put("requestId", requestId)
            .put("ok", error == null)
            .put("candidatos", candidatos)
        if (error != null) payload.put("error", error)
        val js = "window.jkRecibirFuentes&&window.jkRecibirFuentes(" + payload.toString() + ");"
        principal.post {
            if (cerrado) return@post
            try { webView.evaluateJavascript(js, null) } catch (e: Exception) { }
        }
    }

    // ============================================================
    // Ciclo de vida
    // ============================================================

    /** Llamar en onDestroy: corta los hilos y deja de contestar a un WebView que se va. */
    fun cerrar() {
        cerrado = true
        principal.removeCallbacksAndMessages(null)
        hilos.shutdownNow()
    }
}
