package com.jhaket.iptv

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.UUID

/**
 * Marcadores, historial y dominios permitidos del navegador privado.
 * Todo queda en el teléfono (SharedPreferences, en JSON). No se manda nada al servidor.
 * Las entradas las carga el usuario a mano; acá no se busca ni se junta nada de otras páginas.
 */
class MarcadoresLocales(ctx: Context) {

    data class Entrada(
        val id: String,
        var titulo: String,
        var url: String,
        var categoria: String,              // "pelicula" | "serie" | "canal"
        var etiquetas: List<String>,
        var estado: String,                 // "verificado" | "caido" | "pendiente"
        var fechaUltimaVerificacion: Long,  // 0 = nunca
        val historial: Boolean = false,
    )

    private val prefs = ctx.getSharedPreferences("jk_marcadores", Context.MODE_PRIVATE)

    // ===== Entradas =====
    fun todas(): MutableList<Entrada> {
        val lista = mutableListOf<Entrada>()
        try {
            val a = JSONArray(prefs.getString("entradas", "[]"))
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                val et = o.optJSONArray("etiquetas")
                lista.add(Entrada(
                    id = o.optString("id"),
                    titulo = o.optString("titulo"),
                    url = o.optString("url"),
                    categoria = o.optString("categoria", "pelicula"),
                    etiquetas = if (et == null) emptyList() else (0 until et.length()).map { et.optString(it) }.filter { it.isNotBlank() },
                    estado = o.optString("estado", "pendiente"),
                    fechaUltimaVerificacion = o.optLong("fechaUltimaVerificacion", 0L),
                    historial = o.optBoolean("historial", false),
                ))
            }
        } catch (e: Throwable) { }
        return lista
    }

    private fun guardarTodas(lista: List<Entrada>) {
        val a = JSONArray()
        for (e in lista) a.put(JSONObject()
            .put("id", e.id).put("titulo", e.titulo).put("url", e.url)
            .put("categoria", e.categoria).put("etiquetas", JSONArray(e.etiquetas))
            .put("estado", e.estado).put("fechaUltimaVerificacion", e.fechaUltimaVerificacion)
            .put("historial", e.historial))
        prefs.edit().putString("entradas", a.toString()).apply()
    }

    fun agregar(titulo: String, url: String, categoria: String, etiquetas: List<String>): Entrada {
        val lista = todas()
        // Si la misma dirección ya estaba guardada como marcador, se actualiza en vez de duplicarla.
        lista.firstOrNull { !it.historial && mismaUrl(it.url, url) }?.let {
            it.titulo = titulo; it.categoria = categoria; it.etiquetas = etiquetas
            guardarTodas(lista); return it
        }
        val e = Entrada(UUID.randomUUID().toString(), titulo.trim().take(120), url.trim(), categoria,
            etiquetas.map { it.trim() }.filter { it.isNotEmpty() }.take(12), "pendiente", 0L)
        lista.add(0, e)
        guardarTodas(lista.take(MAX_ENTRADAS))
        return e
    }

    fun actualizar(e: Entrada) {
        val lista = todas()
        val i = lista.indexOfFirst { it.id == e.id }
        if (i >= 0) { lista[i] = e; guardarTodas(lista) }
    }

    fun borrar(id: String) = guardarTodas(todas().filter { it.id != id })

    fun borrarHistorial() = guardarTodas(todas().filter { !it.historial })

    fun marcar(id: String, estado: String) {
        val lista = todas()
        lista.firstOrNull { it.id == id }?.let {
            it.estado = estado
            it.fechaUltimaVerificacion = System.currentTimeMillis()
            guardarTodas(lista)
        }
    }

    /** Historial: solo si el usuario lo activó. Se guarda la página como "pendiente", sin categoría elegida. */
    fun anotarHistorial(titulo: String, url: String) {
        if (!guardaHistorial() || !url.startsWith("http")) return
        val lista = todas()
        val previa = lista.indexOfFirst { it.historial && mismaUrl(it.url, url) }
        if (previa >= 0) lista.removeAt(previa)
        lista.add(0, Entrada(UUID.randomUUID().toString(), titulo.ifBlank { url }.take(120), url, "pelicula",
            emptyList(), "pendiente", 0L, historial = true))
        // El historial se recorta solo para no crecer sin fin.
        val marcadores = lista.filter { !it.historial }
        val hist = lista.filter { it.historial }.take(MAX_HISTORIAL)
        guardarTodas(hist + marcadores)
    }

    // ===== Búsqueda local =====
    /** Filtra por título o etiqueta. Primero los que coinciden y están verificados. */
    fun buscar(texto: String, incluirHistorial: Boolean = true): List<Entrada> {
        val q = normalizar(texto)
        val modo = modoLista()
        val permitidos = dominiosPermitidos()
        return todas()
            .filter { incluirHistorial || !it.historial }
            .filter { e ->
                q.isEmpty() || normalizar(e.titulo).contains(q) || e.etiquetas.any { normalizar(it).contains(q) }
            }
            .filter { modo != "solo" || permitidos.isEmpty() || hostPermitido(it.url, permitidos) }
            .sortedWith(compareBy<Entrada>(
                { if (modo == "priorizar" && permitidos.isNotEmpty() && !hostPermitido(it.url, permitidos)) 1 else 0 },
                { if (it.historial) 1 else 0 },
                { when (it.estado) { "verificado" -> 0; "pendiente" -> 1; else -> 2 } },
                { if (q.isNotEmpty() && normalizar(it.titulo).startsWith(q)) 0 else 1 },
                { -it.fechaUltimaVerificacion },
            ))
            .take(50)
    }

    /** La próxima dirección guardada con el mismo título que no esté marcada como caída. */
    fun siguienteDelTitulo(actual: Entrada): Entrada? {
        val t = normalizar(actual.titulo)
        val permitidos = dominiosPermitidos()
        val modo = modoLista()
        return todas().filter {
            !it.historial && it.id != actual.id && normalizar(it.titulo) == t && it.estado != "caido" &&
                (modo != "solo" || permitidos.isEmpty() || hostPermitido(it.url, permitidos))
        }.sortedBy { if (it.estado == "verificado") 0 else 1 }.firstOrNull()
    }

    // ===== Dominios permitidos =====
    /** "off" | "priorizar" | "solo" */
    fun modoLista(): String = prefs.getString("wlModo", "off") ?: "off"
    fun setModoLista(m: String) = prefs.edit().putString("wlModo", m).apply()

    fun dominiosPermitidos(): List<String> = try {
        val a = JSONArray(prefs.getString("whitelist", "[]"))
        (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
    } catch (e: Throwable) { emptyList() }

    fun setDominiosPermitidos(texto: String) {
        val lista = texto.split('\n', ',', ' ')
            .map { limpiarDominio(it) }
            .filter { it.contains('.') }
            .distinct().take(200)
        prefs.edit().putString("whitelist", JSONArray(lista).toString()).apply()
    }

    fun guardaHistorial(): Boolean = prefs.getBoolean("historial", false)
    fun setGuardaHistorial(v: Boolean) = prefs.edit().putBoolean("historial", v).apply()

    fun hostPermitido(url: String, permitidos: List<String> = dominiosPermitidos()): Boolean {
        val h = try { (Uri.parse(url).host ?: "").lowercase().removePrefix("www.") } catch (e: Throwable) { "" }
        if (h.isEmpty()) return false
        return permitidos.any { h == it || h.endsWith(".$it") }
    }

    companion object {
        const val MAX_ENTRADAS = 2000
        const val MAX_HISTORIAL = 300

        fun normalizar(s: String): String =
            Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "")
                .replace(Regex("[^a-z0-9 ]+"), " ")
                .replace(Regex("\\s+"), " ").trim()

        fun limpiarDominio(s: String): String {
            var d = s.trim().lowercase()
            d = d.removePrefix("https://").removePrefix("http://")
            d = d.substringBefore('/').substringBefore(':').removePrefix("www.").trim('.')
            return d
        }

        fun mismaUrl(a: String, b: String): Boolean =
            a.trim().trimEnd('/').equals(b.trim().trimEnd('/'), ignoreCase = true)
    }
}
