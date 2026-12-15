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
 * También se pueden cargar entradas por ficha, con claves armadas a partir de los datos
 * del contenido (ver claveDeFicha):  "movie|mi curso de cocina|2024", "series|mi serie|1|3".
 * No busca nada en internet ni consulta servidores: solo traduce identificadores o fichas
 * de TU catálogo a sus enlaces. Si no está en el catálogo, no hay fuente.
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
        val crudo = try { JSONObject(limpio) } catch (e: Exception) { return }    // solo JSON válido
        // Las claves por ficha ("movie|Mi Curso|2024") se guardan normalizadas, igual que
        // como se buscan: así no importan mayúsculas, acentos ni signos.
        val guardado = JSONObject()
        crudo.keys().forEach { k ->
            val partes = k.split("|")
            val clave = if (partes.size >= 2) (listOf(partes[0].trim().lowercase(), normalizar(partes[1])) + partes.drop(2).map { it.trim() }).joinToString("|") else k
            guardado.put(clave, crudo.get(k))
        }
        p.putString(CLAVE_CATALOGO, guardado.toString()).apply()
    }

    // ============================================================
    // Resolución (hilo en segundo plano)
    // ============================================================

    /**
     * Junta las fuentes del catálogo propio para este pedido:
     *  1. por identificador (sourceKey o itemId), si viene;
     *  2. por los datos de la ficha (type, title/normalizedTitle, year, season, episode).
     * Deduplica por url, ordena por priority y devuelve como mucho MAX_CANDIDATOS.
     * Cada objeto: { url, label, kind: "stream" | "page", priority }.
     */
    private fun resolverCandidatos(peticion: JSONObject): JSONArray {
        val catalogo = leerCatalogo() ?: return JSONArray()
        val juntas = ArrayList<JSONObject>()

        val id = peticion.optString("sourceKey", "").trim().ifEmpty { peticion.optString("itemId", "").trim() }
        if (ID_VALIDO.matches(id)) juntas.addAll(entradasDe(catalogo, id))

        juntas.addAll(resolverDesdeFicha(catalogo, peticion))

        val vistas = HashSet<String>()
        val unicas = juntas.filter { vistas.add(it.optString("url")) }
            .sortedBy { it.optInt("priority") }
            .take(MAX_CANDIDATOS)
        return JSONArray().apply { unicas.forEach { put(it) } }
    }

    /**
     * Fuentes propias según la ficha: arma las claves del catálogo con los datos del
     * contenido y las busca ahí. Primero la más precisa (con año, o con temporada y
     * episodio), después la general. Solo consulta TU catálogo local.
     */
    private fun resolverDesdeFicha(catalogo: JSONObject, peticion: JSONObject): List<JSONObject> {
        val claves = clavesDeFicha(peticion)
        val out = ArrayList<JSONObject>()
        claves.forEachIndexed { orden, clave ->
            // Las de claves más generales quedan después de las precisas.
            entradasDe(catalogo, clave).forEach { o -> o.put("priority", o.optInt("priority") + orden * 100); out.add(o) }
        }
        return out
    }

    /** Claves de catálogo para una ficha: "tipo|titulo normalizado|año" o "series|titulo|T|E". */
    private fun clavesDeFicha(p: JSONObject): List<String> {
        val tipo = p.optString("type", "movie").let { if (it == "series" || it == "live") it else "movie" }
        val titulo = normalizar(p.optString("normalizedTitle", "").ifBlank { p.optString("title", "") })
        if (titulo.isEmpty()) return emptyList()
        val anio = p.optString("year", "").trim().takeIf { Regex("^(19|20)\\d{2}$").matches(it) }
        val temp = p.optInt("season", -1)
        val ep = p.optInt("episode", -1)
        val claves = ArrayList<String>()
        if (tipo == "series" && temp >= 0 && ep >= 0) claves.add("series|$titulo|$temp|$ep")
        if (anio != null) claves.add("$tipo|$titulo|$anio")
        claves.add("$tipo|$titulo")
        return claves.distinct()
    }

    /** Minúsculas, sin acentos ni signos, espacios simples: igual al cargar y al buscar. */
    private fun normalizar(t: String): String =
        java.text.Normalizer.normalize(t.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9 ]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(120)

    private fun leerCatalogo(): JSONObject? {
        val texto = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(CLAVE_CATALOGO, null) ?: return null
        return try { JSONObject(texto) } catch (e: Exception) { null }
    }

    /** Las entradas válidas guardadas bajo una clave (http/https, tipo conocido). */
    private fun entradasDe(catalogo: JSONObject, clave: String): List<JSONObject> {
        val crudas = catalogo.optJSONArray(clave) ?: return emptyList()
        val out = ArrayList<JSONObject>()
        for (i in 0 until crudas.length()) {
            val o = crudas.optJSONObject(i) ?: continue
            val url = o.optString("url", "").trim()
            if (!(url.startsWith("https://") || url.startsWith("http://"))) continue
            out.add(JSONObject()
                .put("url", url)
                .put("label", o.optString("label", "Fuente ${i + 1}").take(80))
                .put("kind", if (o.optString("kind") == "page") "page" else "stream")
                .put("priority", o.optInt("priority", i)))
        }
        return out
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
        // Se manda como texto entre comillas (JSONObject.quote): la pantalla lo recibe como
        // string y lo convierte con JSON.parse (jkRecibirFuentes acepta las dos formas).
        val js = "window.jkRecibirFuentes&&window.jkRecibirFuentes(" + JSONObject.quote(payload.toString()) + ");"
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
