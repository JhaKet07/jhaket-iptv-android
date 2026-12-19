package com.jhaket.iptv

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.app.AlertDialog
import android.text.Editable
import android.text.TextWatcher
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream

/**
 * Navegador privado de JhaKet (sólo lo abre el administrador, desde "Agregar contenido").
 *
 *  - Marcadores locales (★): búsqueda por título/etiqueta, dominios permitidos, aviso y
 *    «probar la siguiente» si un marcador no carga. El historial es opcional y queda en el teléfono.
 *  - Privado: no guarda historial salvo que se active; al cerrarlo se borran las cookies y los datos de los sitios
 *    que se visitaron (sin tocar la sesión de JhaKet).
 *  - Bloquea anuncios conocidos, ventanas emergentes y las redirecciones a otros sitios que
 *    no pidió el usuario.
 *  - Mientras se navega, va juntando los videos que cargan las páginas: HLS (.m3u8), DASH
 *    (.mpd), transmisiones .ts enteras, videos (.mp4, .mkv…) y listas .m3u. Cada uno se puede
 *    "Probar" en el reproductor de JhaKet o "Agregar" a la lista.
 *  - Si no aparece ningún enlace, junta los reproductores de la página (código iframe) para
 *    agregarlos como "reproductor de una página web".
 *  - Modo escritorio: la página ve una computadora con Windows (agente, pantalla, sin táctil),
 *    no un teléfono con "ver como escritorio".
 *  - "Guardar página como canal": agrega la página como canal de página (la app busca el
 *    stream sola cada vez que se abre, porque estos enlaces suelen vencer).
 *
 * Devuelve a la app (extra "resultado"): {tipo: "stream"|"pagina"|"embed", url, titulo, h}
 */
class NavegadorActivity : Activity() {

    private data class Hallado(val url: String, val cabeceras: Map<String, String>, val pagina: String, val tipo: String)
    private data class Marco(val url: String, val ancho: Int, val alto: Int)

    private lateinit var web: WebView
    private lateinit var barraUrl: EditText
    private lateinit var progreso: ProgressBar
    private lateinit var bStreams: TextView
    private lateinit var panel: LinearLayout
    private lateinit var listaPanel: LinearLayout
    private val manejador = Handler(Looper.getMainLooper())
    private val hallados = LinkedHashMap<String, Hallado>()
    private val marcos = LinkedHashMap<String, Marco>()          // reproductores (iframe) de la página
    private val carpetasTs = HashSet<String>()                    // un solo .ts por carpeta (no cada pedacito)
    private val hostsHls = HashSet<String>()                      // si un sitio ya dio un .m3u8, sus .ts son pedacitos
    private var escritorio = false
    private var uaMovil = ""
    private var metadataMovil: UserAgentMetadata? = null
    private var scriptPc: ScriptHandler? = null
    private lateinit var bModo: TextView
    private val visitados = LinkedHashSet<String>()     // orígenes visitados, para borrarlos al salir
    private var esTv = false

    // ===== Marcadores locales, historial y dominios permitidos =====
    private lateinit var marcadores: MarcadoresLocales
    private lateinit var sugerencias: LinearLayout
    private lateinit var listaSugerencias: LinearLayout
    private lateinit var aviso: LinearLayout
    private var entradaActual: MarcadoresLocales.Entrada? = null
    private var falloCarga = false

    private val ROJO = 0xFFFF3B47.toInt()
    private val NARANJA = 0xFFFF7A45.toInt()
    private val FONDO = 0xFF0B0C11.toInt()
    private val PANEL = 0xFF15171F.toInt()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun boton(texto: String, primario: Boolean = false, accion: () -> Unit) = TextView(this).apply {
        text = texto
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(9), dp(14), dp(9))
        background = if (primario)
            GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(ROJO, NARANJA)).apply { cornerRadius = dp(10).toFloat() }
        else GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0x22FFFFFF) }
        isFocusable = true
        isClickable = true
        setOnClickListener { accion() }
        setOnFocusChangeListener { v, f -> v.alpha = if (f) 1f else 0.92f; v.scaleX = if (f) 1.06f else 1f; v.scaleY = v.scaleX }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        esTv = packageManager.hasSystemFeature("android.software.leanback")
        marcadores = MarcadoresLocales(this)

        val raiz = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(FONDO) }

        // ===== Barra de arriba: cerrar, "Privado", dirección, recargar =====
        val arriba = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(PANEL)
        }
        arriba.addView(boton("✕") { finish() })
        val privado = TextView(this).apply {
            text = "Privado"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(ROJO, NARANJA)).apply { cornerRadius = dp(20).toFloat() }
        }
        arriba.addView(privado, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        barraUrl = EditText(this).apply {
            setSingleLine(true)
            hint = "Buscá o escribí una dirección"
            setHintTextColor(0x88FFFFFF.toInt())
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0x14FFFFFF) }
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setSelectAllOnFocus(true)
            setOnEditorActionListener { _, accion, ev ->
                if (accion == EditorInfo.IME_ACTION_GO || (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                    ir(text.toString()); true
                } else false
            }
        }
        arriba.addView(barraUrl, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8); rightMargin = dp(8) })
        barraUrl.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { if (barraUrl.hasFocus()) pintarSugerencias(s?.toString() ?: "") }
        })
        barraUrl.setOnFocusChangeListener { _, f ->
            if (f) pintarSugerencias(if ((barraUrl.text?.toString() ?: "").startsWith("http")) "" else barraUrl.text.toString())
        }
        arriba.addView(boton("★") { menuMarcadores() }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) })
        bModo = boton("📱") { alternarEscritorio() }
        arriba.addView(bModo, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) })
        arriba.addView(boton("↻") { web.reload() })
        raiz.addView(arriba, LinearLayout.LayoutParams(-1, -2))

        progreso = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(NARANJA)
        }
        raiz.addView(progreso, LinearLayout.LayoutParams(-1, dp(3)))

        // ===== La página, con el panel de streams encima =====
        val medio = FrameLayout(this)
        web = WebView(this)
        medio.addView(web, FrameLayout.LayoutParams(-1, -1))

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF20B0C11.toInt())
            setPadding(dp(12), dp(12), dp(12), dp(12))
            visibility = View.GONE
        }
        panel.addView(TextView(this).apply {
            text = "Videos encontrados en esta navegación"
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); typeface = Typeface.DEFAULT_BOLD
        })
        panel.addView(TextView(this).apply {
            text = "Dale play al video en la página y van a aparecer acá (HLS, DASH, .ts, .mp4…). Si no aparece ningún enlace, abajo están los reproductores de la página para agregarlos con su código iframe. Los enlaces suelen vencer: para un canal fijo conviene «Guardar página como canal»."
            setTextColor(0xAAFFFFFF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(10))
        })
        listaPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(ScrollView(this).apply { addView(listaPanel) }, LinearLayout.LayoutParams(-1, 0, 1f))
        medio.addView(panel, FrameLayout.LayoutParams(-1, -1))

        // Sugerencias de la búsqueda local (marcadores e historial), debajo de la barra.
        sugerencias = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF515171F.toInt())
            setPadding(dp(8), dp(6), dp(8), dp(8))
            visibility = View.GONE
        }
        listaSugerencias = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sugerencias.addView(ScrollView(this).apply { addView(listaSugerencias) }, LinearLayout.LayoutParams(-1, -2))
        medio.addView(sugerencias, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Aviso cuando un marcador no carga, con el botón para probar la siguiente dirección.
        aviso = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF20B0C11.toInt())
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        medio.addView(aviso, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        raiz.addView(medio, LinearLayout.LayoutParams(-1, 0, 1f))

        // ===== Barra de abajo =====
        val abajo = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(PANEL)
        }
        abajo.addView(boton("‹") { if (web.canGoBack()) web.goBack() })
        bStreams = boton("Videos (0)") { alternarPanel() }
        abajo.addView(bStreams, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8); rightMargin = dp(8) })
        abajo.addView(boton("Guardar página como canal", primario = true) { guardarPagina() })
        raiz.addView(abajo, LinearLayout.LayoutParams(-1, -2))

        setContentView(raiz)
        prepararWeb()

        val inicial = intent.getStringExtra("url")?.trim().orEmpty()
        if (inicial.isNotEmpty()) ir(inicial) else {
            barraUrl.requestFocus()
            if (!esTv) manejador.postDelayed({
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(barraUrl, 0)
            }, 300)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun prepararWeb() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            @Suppress("DEPRECATION")
            saveFormData = false
            setSupportMultipleWindows(true)              // las ventanas nuevas pasan por onCreateWindow (se bloquean)
            javaScriptCanOpenWindowsAutomatically = false
        }
        try { CookieManager.getInstance().setAcceptThirdPartyCookies(web, true) } catch (e: Throwable) { }
        // Privado: no se avisa a las páginas el nombre de la app (cabecera X-Requested-With).
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST))
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(web.settings, emptySet())
        } catch (e: Throwable) { }
        uaMovil = web.settings.userAgentString ?: ""
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA))
                metadataMovil = WebSettingsCompat.getUserAgentMetadata(web.settings)
        } catch (e: Throwable) { }
        escritorio = getSharedPreferences("jhaket", MODE_PRIVATE).getBoolean("navEscritorio", false)
        aplicarModo()

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url.toString()
                if (Detector.esPublicidad(u)) return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                if (Detector.tipoMedio(u) != null) {
                    val ref = request.requestHeaders?.entries?.firstOrNull { it.key.equals("Referer", true) }?.value
                    manejador.post { agregarHallado(u, ref) }
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                val esquema = u.scheme?.lowercase() ?: ""
                if (esquema != "http" && esquema != "https") return true             // intent://, market://, apps: no
                if (Detector.esPublicidad(u.toString())) return true
                if (request.isForMainFrame && !puedeAbrir(u.toString())) { avisarBloqueo(u.toString()); return true }
                if (request.isForMainFrame && Build.VERSION.SDK_INT >= 24) {
                    // Redirección a otro sitio que no pidió el usuario (típico de los anuncios): se frena.
                    val actual = Uri.parse(view.url ?: "").host ?: ""
                    val otroSitio = actual.isNotEmpty() && dominio(u.host ?: "") != dominio(actual)
                    if (otroSitio && !request.hasGesture() && !request.isRedirect) return true
                }
                return false
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (url != null && url.startsWith("http")) {
                    if (!barraUrl.hasFocus()) barraUrl.setText(url)
                    Detector.origen(url).takeIf { it.isNotEmpty() }?.let { visitados.add(it) }
                    if (marcos.isNotEmpty()) { marcos.clear(); actualizarContador() }
                    if (Detector.tipoMedio(url) != null) agregarHallado(url, null)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) falloMarcador()
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                if (request.isForMainFrame && errorResponse.statusCode >= 400) falloMarcador()
            }

            override fun onPageFinished(view: WebView, url: String?) {
                val e = entradaActual
                if (e != null && !falloCarga) {
                    marcadores.marcar(e.id, "verificado")
                    entradaActual = null
                }
                if (url != null && url.startsWith("http") && !falloCarga) marcadores.anotarHistorial(view.title ?: "", url)
                manejador.removeCallbacks(leerVideos)
                manejador.postDelayed(leerVideos, 1500)
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, p: Int) {
                progreso.progress = p
                progreso.visibility = if (p >= 100) View.INVISIBLE else View.VISIBLE
            }
            // Ventanas emergentes: bloqueadas, salvo las que abre el usuario para iniciar sesión
            // ("Iniciar con Facebook / Google…") o del mismo sitio. Se muestran encima.
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (!isUserGesture || ventana != null) return false
                return abrirVentana(resultMsg)
            }
        }
    }

    /** Además de los pedidos, se miran los <video> de la página cada tanto. */
    private val leerVideos = object : Runnable {
        override fun run() {
            if (isFinishing) return
            web.evaluateJavascript(JS_PAGINA) { r ->
                try {
                    val texto = org.json.JSONArray("[$r]").optString(0, "")
                    if (texto.isNotEmpty()) {
                        val j = JSONObject(texto)
                        val m = j.optJSONArray("m")
                        if (m != null) for (i in 0 until m.length()) {
                            val u = Detector.limpiar(m.optString(i))
                            if (Detector.tipoMedio(u) != null) agregarHallado(u, null)
                        }
                        val f = j.optJSONArray("f")
                        if (f != null) for (i in 0 until f.length()) {
                            val o = f.optJSONObject(i) ?: continue
                            agregarMarco(Detector.limpiar(o.optString("u")), o.optInt("w"), o.optInt("h"))
                        }
                    }
                } catch (e: Throwable) { }
            }
            manejador.postDelayed(this, 3000)
        }
    }

    /* ===== Ventanas de inicio de sesión =====
       Muchos sitios (Stremio, por ejemplo) abren "Iniciar con Facebook" en una ventana
       nueva y esperan a que se cierre sola. Esa ventana se muestra encima de la página,
       comparte las cookies y, al terminar, se cierra y la página queda con la sesión. */
    private var ventana: WebView? = null
    private var capaVentana: FrameLayout? = null

    private fun ventanaPermitida(u: Uri, origen: String): Boolean {
        val h = (u.host ?: "").lowercase()
        if (h.isEmpty()) return false
        if (Detector.esPublicidad(u.toString())) return false
        if (origen.isNotEmpty() && dominio(h) == dominio(origen)) return true
        return DOMINIOS_LOGIN.any { h == it || h.endsWith(".$it") }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun abrirVentana(resultMsg: Message): Boolean {
        val origen = Uri.parse(web.url ?: "").host ?: ""
        val hijo = WebView(this)
        hijo.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            userAgentString = web.settings.userAgentString
            @Suppress("DEPRECATION")
            saveFormData = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }
        try { CookieManager.getInstance().setAcceptThirdPartyCookies(hijo, true) } catch (e: Throwable) { }
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST))
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(hijo.settings, emptySet())
        } catch (e: Throwable) { }
        var revisada = false
        val revisar: (String?) -> Boolean = revisar@{ url ->
            if (revisada || url == null || !url.startsWith("http")) return@revisar true
            revisada = true
            val u = Uri.parse(url)
            if (!ventanaPermitida(u, origen)) {
                manejador.post { cerrarVentana(hijo) }
                return@revisar false
            }
            Detector.origen(url).takeIf { it.isNotEmpty() }?.let { visitados.add(it) }
            manejador.post { mostrarVentana(hijo) }
            true
        }
        hijo.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val esquema = request.url.scheme?.lowercase() ?: ""
                if (esquema != "http" && esquema != "https") return true
                return !revisar(request.url.toString())
            }
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                revisar(url)
                if (url != null && url.startsWith("http")) Detector.origen(url).takeIf { it.isNotEmpty() }?.let { visitados.add(it) }
            }
        }
        hijo.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView) { cerrarVentana(hijo) }
        }
        ventana = hijo
        (resultMsg.obj as WebView.WebViewTransport).webView = hijo
        resultMsg.sendToTarget()
        // Si en unos segundos no cargó nada permitido, se descarta en silencio.
        manejador.postDelayed({ if (ventana === hijo && capaVentana == null && !revisada) cerrarVentana(hijo) }, 15000)
        return true
    }

    private fun mostrarVentana(hijo: WebView) {
        if (ventana !== hijo || capaVentana != null) return
        val capa = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#CC000000")); isClickable = true }
        val caja = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(FONDO) }
        val barra = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8)) }
        barra.addView(TextView(this).apply {
            text = "Iniciar sesión"; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        barra.addView(boton("✕") { cerrarVentana(hijo) })
        caja.addView(barra, LinearLayout.LayoutParams(-1, -2))
        (hijo.parent as? android.view.ViewGroup)?.removeView(hijo)
        caja.addView(hijo, LinearLayout.LayoutParams(-1, 0, 1f))
        capa.addView(caja, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(8), dp(28), dp(8), dp(16)) })
        addContentView(capa, android.view.ViewGroup.LayoutParams(-1, -1))
        capaVentana = capa
        hijo.requestFocus()
    }

    private fun cerrarVentana(hijo: WebView) {
        if (ventana !== hijo) return
        ventana = null
        try { (capaVentana?.parent as? android.view.ViewGroup)?.removeView(capaVentana) } catch (e: Throwable) { }
        capaVentana = null
        try { hijo.stopLoading(); hijo.destroy() } catch (e: Throwable) { }
        web.requestFocus()
    }

    private fun dominio(host: String): String {
        val partes = host.lowercase().removePrefix("www.").split('.')
        return if (partes.size >= 2) partes.takeLast(2).joinToString(".") else host
    }

    private fun ir(texto: String, desde: MarcadoresLocales.Entrada? = null) {
        val t = texto.trim()
        if (t.isEmpty()) return
        entradaActual = desde
        falloCarga = false
        ocultarSugerencias()
        aviso.visibility = View.GONE
        val url = when {
            Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(t) -> t
            !t.contains(' ') && Regex("""^[a-z0-9-]+(\.[a-z0-9-]+)+(:\d+)?(/.*)?$""", RegexOption.IGNORE_CASE).matches(t) -> "https://$t"
            else -> "https://www.google.com/search?q=" + Uri.encode(t)
        }
        if (!puedeAbrir(url)) { avisarBloqueo(url); return }
        barraUrl.setText(url)
        barraUrl.clearFocus()
        ocultarSugerencias()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(barraUrl.windowToken, 0)
        web.requestFocus()
        web.loadUrl(url)
    }

    private fun agregarHallado(url: String, referer: String?) {
        val u = Detector.limpiar(url)
        if (hallados.containsKey(u)) return
        val tipo = Detector.tipoMedio(u) ?: return
        val host = Uri.parse(u).host ?: ""
        if (tipo == "HLS") hostsHls.add(host)
        if (tipo == "TS") {
            // Los pedacitos de un HLS no son una transmisión: se descartan.
            if (host in hostsHls || Detector.esSegmento(u)) return
            val carpeta = u.substringBefore('?').substringBeforeLast('/')
            if (!carpetasTs.add(carpeta)) return
        }
        if (Detector.esPublicidad(u)) return
        val pagina = web.url ?: ""
        hallados[u] = Hallado(u, Detector.cabecerasPara(u, pagina, referer), pagina, tipo)
        actualizarContador()
        pintarLista()
    }

    /** Reproductores de la página (código iframe): el plan B cuando no aparece ningún enlace. */
    private fun agregarMarco(url: String, ancho: Int, alto: Int) {
        if (!url.startsWith("http") || marcos.containsKey(url) || Detector.esPublicidad(url)) return
        if (ancho in 1..119 || alto in 1..79) return          // los chiquitos son publicidad o rastreo
        if (url.substringBefore('?').substringBefore('#') == (web.url ?: "").substringBefore('?').substringBefore('#')) return
        marcos[url] = Marco(url, ancho, alto)
        actualizarContador()
        if (panel.visibility == View.VISIBLE) pintarLista()
    }

    private fun actualizarContador() {
        bStreams.text = if (marcos.isEmpty()) "Videos (${hallados.size})" else "Videos (${hallados.size}) · Iframes (${marcos.size})"
        if (hallados.isNotEmpty() || marcos.isNotEmpty()) (bStreams.background as? GradientDrawable)?.setColor(0x55FF7A45)
    }

    // ===== Modo escritorio =====
    private fun alternarEscritorio() {
        escritorio = !escritorio
        getSharedPreferences("jhaket", MODE_PRIVATE).edit().putBoolean("navEscritorio", escritorio).apply()
        aplicarModo()
        android.widget.Toast.makeText(this, if (escritorio) "Modo escritorio: la página ve una computadora" else "Modo teléfono", android.widget.Toast.LENGTH_SHORT).show()
        if ((web.url ?: "").startsWith("http")) web.reload()
    }

    private fun aplicarModo() {
        val st = web.settings
        st.userAgentString = if (escritorio) UA_PC else uaMovil
        st.useWideViewPort = true
        st.loadWithOverviewMode = true
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                if (escritorio) {
                    val marcas = listOf(
                        UserAgentMetadata.BrandVersion.Builder().setBrand("Google Chrome").setMajorVersion("131").setFullVersion("131.0.6778.86").build(),
                        UserAgentMetadata.BrandVersion.Builder().setBrand("Chromium").setMajorVersion("131").setFullVersion("131.0.6778.86").build(),
                        UserAgentMetadata.BrandVersion.Builder().setBrand("Not_A Brand").setMajorVersion("24").setFullVersion("24.0.0.0").build(),
                    )
                    WebSettingsCompat.setUserAgentMetadata(st, UserAgentMetadata.Builder()
                        .setBrandVersionList(marcas)
                        .setFullVersion("131.0.6778.86")
                        .setPlatform("Windows")
                        .setPlatformVersion("10.0.0")
                        .setArchitecture("x86")
                        .setModel("")
                        .setMobile(false)
                        .setBitness(64)
                        .setWow64(false)
                        .build())
                } else metadataMovil?.let { WebSettingsCompat.setUserAgentMetadata(st, it) }
            }
        } catch (e: Throwable) { }
        try {
            scriptPc?.remove(); scriptPc = null
            if (escritorio && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                scriptPc = WebViewCompat.addDocumentStartJavaScript(web, JS_PC, setOf("*"))
        } catch (e: Throwable) { }
        bModo.text = if (escritorio) "🖥" else "📱"
    }

    private fun alternarPanel() {
        panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        if (panel.visibility == View.VISIBLE) { pintarLista(); listaPanel.getChildAt(0)?.requestFocus() }
    }

    private fun pintarLista() {
        listaPanel.removeAllViews()
        if (hallados.isEmpty()) {
            listaPanel.addView(TextView(this).apply {
                text = if (marcos.isEmpty()) "Todavía no apareció ningún video." else "No apareció ningún enlace directo. Probá con un reproductor de la página (abajo)."
                setTextColor(0x88FFFFFF.toInt()); setPadding(0, dp(12), 0, dp(8))
            })
        }
        for (h in hallados.values.reversed()) {
            val fila = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0x12FFFFFF) }
            }
            fila.addView(TextView(this).apply {
                text = h.tipo
                setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f); typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(8), dp(2), dp(8), dp(2))
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(ROJO, NARANJA)).apply { cornerRadius = dp(20).toFloat() }
            }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(6) })
            fila.addView(TextView(this).apply {
                text = h.url
                setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE
            })
            val acciones = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
            acciones.addView(boton("▶ Probar") { probar(h) })
            acciones.addView(boton("＋ Agregar", primario = true) { devolver("stream", h.url, h.cabeceras) },
                LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
            fila.addView(acciones)
            listaPanel.addView(fila, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        pintarMarcos()
    }

    /** Plan B: los reproductores de la página, para agregarlos con su código iframe. */
    private fun pintarMarcos() {
        listaPanel.addView(TextView(this).apply {
            text = "Reproductores de la página (código iframe)"
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(14), 0, dp(4))
        })
        listaPanel.addView(TextView(this).apply {
            text = "Se agregan como «reproductor de una página web»: la transmisión se ve con el reproductor de esa página. «Abrir» entra al reproductor para buscar el enlace directo adentro."
            setTextColor(0xAAFFFFFF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(8))
        })
        for (m in marcos.values.reversed()) {
            val fila = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0x12FFFFFF) }
            }
            fila.addView(TextView(this).apply {
                text = (if (m.ancho > 0) "${m.ancho}×${m.alto} · " else "") + m.url
                setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE
            })
            val acciones = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
            acciones.addView(boton("Abrir") { panel.visibility = View.GONE; ir(m.url) })
            acciones.addView(boton("＋ Agregar como reproductor web", primario = true) { devolver("embed", m.url, emptyMap()) },
                LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
            fila.addView(acciones)
            listaPanel.addView(fila, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        val actual = web.url ?: ""
        if (actual.startsWith("http")) {
            listaPanel.addView(boton("＋ Agregar esta página como reproductor web") { devolver("embed", actual, emptyMap()) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
    }

    /** Lo abre en el reproductor de JhaKet con las cabeceras que necesita. */
    private fun probar(h: Hallado) {
        val item = JSONObject().put("u", h.url).put("n", web.title ?: "Prueba").put("live", true)
        if (h.cabeceras.isNotEmpty()) item.put("h", JSONObject(h.cabeceras as Map<*, *>))
        val datos = JSONObject().put("items", org.json.JSONArray().put(item)).put("index", 0).put("admin", true)
        try { startActivity(Intent(this, PlayerActivity::class.java).putExtra("datos", datos.toString())) } catch (e: Exception) { }
    }

    private fun guardarPagina() {
        val url = web.url ?: ""
        if (!url.startsWith("http")) return
        devolver("pagina", url, emptyMap())
    }

    private fun devolver(tipo: String, url: String, cabeceras: Map<String, String>) {
        val r = JSONObject()
            .put("tipo", tipo)
            .put("url", url)
            .put("titulo", limpiarTitulo(web.title ?: ""))
            .put("pagina", web.url ?: "")
        if (cabeceras.isNotEmpty()) r.put("h", JSONObject(cabeceras as Map<*, *>))
        setResult(RESULT_OK, Intent().putExtra("resultado", r.toString()))
        finish()
    }

    private fun limpiarTitulo(t: String): String =
        t.replace(Regex("""\s*[|\-–—]\s*[^|\-–—]{0,40}$"""), "").trim().take(80)

    @Deprecated("Se mantiene por compatibilidad")
    override fun onBackPressed() {
        val v = ventana
        when {
            v != null && capaVentana != null && v.canGoBack() -> v.goBack()
            v != null -> cerrarVentana(v)
            sugerencias.visibility == View.VISIBLE -> { ocultarSugerencias(); barraUrl.clearFocus(); web.requestFocus() }
            aviso.visibility == View.VISIBLE -> aviso.visibility = View.GONE
            panel.visibility == View.VISIBLE -> panel.visibility = View.GONE
            web.canGoBack() -> web.goBack()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    /** Privado: al salir se borran las cookies y los datos de los sitios visitados (no los de JhaKet). */
    private fun borrarRastros() {
        try {
            val cm = CookieManager.getInstance()
            for (o in visitados) {
                val c = cm.getCookie(o) ?: continue
                for (par in c.split(';')) {
                    val nombre = par.substringBefore('=').trim()
                    if (nombre.isEmpty()) continue
                    cm.setCookie(o, "$nombre=; Max-Age=0; Path=/")
                    val host = Uri.parse(o).host ?: continue
                    cm.setCookie(o, "$nombre=; Max-Age=0; Path=/; Domain=.${dominio(host)}")
                }
                try { WebStorage.getInstance().deleteOrigin(o) } catch (e: Throwable) { }
            }
            cm.flush()
        } catch (e: Throwable) { }
        try { web.clearHistory(); web.clearFormData(); web.clearCache(true) } catch (e: Throwable) { }
    }

    // ======================================================================
    // Marcadores locales, historial y dominios permitidos (todo en el teléfono)
    // ======================================================================

    private fun dialogo() = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun texto(t: String, tam: Float = 13f, color: Int = Color.WHITE, negrita: Boolean = false) = TextView(this).apply {
        text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, tam)
        if (negrita) typeface = Typeface.DEFAULT_BOLD
    }

    private fun campo(pista: String, valor: String, varias: Boolean = false) = EditText(this).apply {
        hint = pista
        setText(valor)
        setHintTextColor(0x88FFFFFF.toInt())
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        if (varias) { minLines = 4; gravity = Gravity.TOP or Gravity.START } else setSingleLine(true)
    }

    private fun nombreEstado(e: String) = when (e) { "verificado" -> "✓ verificado"; "caido" -> "✕ caído"; else -> "• pendiente" }
    private fun colorEstado(e: String) = when (e) { "verificado" -> 0xFF3DDC84.toInt(); "caido" -> ROJO; else -> 0xFFB0B0B0.toInt() }
    private fun nombreCategoria(c: String) = when (c) { "serie" -> "Serie"; "canal" -> "Canal"; else -> "Película" }

    /** Si está activo "solo dominios permitidos", solo se abren esos sitios (y la página del buscador). */
    private fun puedeAbrir(url: String): Boolean {
        if (marcadores.modoLista() != "solo") return true
        val permitidos = marcadores.dominiosPermitidos()
        if (permitidos.isEmpty()) return true
        val h = (Uri.parse(url).host ?: "").lowercase()
        if (h == "google.com" || h.endsWith(".google.com") || h == "duckduckgo.com") return true
        return marcadores.hostPermitido(url, permitidos)
    }

    private fun avisarBloqueo(url: String) {
        val h = Uri.parse(url).host ?: url
        manejador.post {
            android.widget.Toast.makeText(this, "$h no está en tus dominios permitidos", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // ----- Búsqueda en tiempo real -----
    private fun pintarSugerencias(q: String) {
        if (!::listaSugerencias.isInitialized) return
        val res = marcadores.buscar(if (q.startsWith("http")) "" else q).take(8)
        listaSugerencias.removeAllViews()
        if (res.isEmpty()) { sugerencias.visibility = View.GONE; return }
        for (e in res) {
            val fila = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0x12FFFFFF) }
                isFocusable = true; isClickable = true
                setOnClickListener { abrirEntrada(e) }
                setOnLongClickListener { opcionesEntrada(e); true }
                setOnFocusChangeListener { v, f -> (v.background as? GradientDrawable)?.setColor(if (f) 0x40FF7A45 else 0x12FFFFFF) }
            }
            fila.addView(texto((if (e.historial) "🕘 " else "★ ") + e.titulo, 14f, negrita = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            val linea = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            linea.addView(texto(nombreEstado(e.estado), 11f, colorEstado(e.estado), true))
            val extra = buildString {
                append("  ·  "); append(nombreCategoria(e.categoria))
                append("  ·  "); append(Uri.parse(e.url).host ?: "")
                if (e.etiquetas.isNotEmpty()) { append("  ·  "); append(e.etiquetas.joinToString(", ")) }
            }
            linea.addView(texto(extra, 11f, 0xAAFFFFFF.toInt()).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            fila.addView(linea)
            listaSugerencias.addView(fila, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }
        sugerencias.visibility = View.VISIBLE
    }

    private fun ocultarSugerencias() {
        if (::sugerencias.isInitialized) sugerencias.visibility = View.GONE
    }

    private fun abrirEntrada(e: MarcadoresLocales.Entrada) {
        ir(e.url, e)
    }

    // ----- Fallback: el marcador no cargó -----
    private fun falloMarcador() {
        falloCarga = true
        val e = entradaActual ?: return
        entradaActual = null
        marcadores.marcar(e.id, "caido")
        val sig = if (e.historial) null else marcadores.siguienteDelTitulo(e)
        manejador.post { mostrarAvisoFallo(e, sig) }
    }

    private fun mostrarAvisoFallo(e: MarcadoresLocales.Entrada, sig: MarcadoresLocales.Entrada?) {
        aviso.removeAllViews()
        aviso.addView(texto("No cargó «${e.titulo}». Quedó marcado como caído.", 13f, negrita = true))
        val acciones = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        if (sig != null) {
            acciones.addView(boton("Probar la siguiente (${Uri.parse(sig.url).host ?: ""})", primario = true) { abrirEntrada(sig) })
        } else {
            acciones.addView(texto("No hay otra dirección guardada para este título.", 12f, 0xAAFFFFFF.toInt()),
                LinearLayout.LayoutParams(0, -2, 1f))
        }
        acciones.addView(boton("✕") { aviso.visibility = View.GONE }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        aviso.addView(acciones)
        aviso.visibility = View.VISIBLE
        aviso.getChildAt(1)?.let { (it as? LinearLayout)?.getChildAt(0)?.requestFocus() }
    }

    // ----- Menú ★ -----
    private fun menuMarcadores() {
        ocultarSugerencias()
        val opciones = arrayOf("Guardar esta página", "Mis marcadores e historial", "Dominios permitidos y ajustes")
        dialogo().setTitle("Marcadores").setItems(opciones) { _, i ->
            when (i) {
                0 -> dialogoGuardar(null)
                1 -> dialogoLista()
                else -> dialogoDominios()
            }
        }.show()
    }

    private fun dialogoGuardar(editar: MarcadoresLocales.Entrada?) {
        val url0 = editar?.url ?: (web.url ?: "")
        if (editar == null && !url0.startsWith("http")) {
            android.widget.Toast.makeText(this, "Abrí una página primero", android.widget.Toast.LENGTH_SHORT).show(); return
        }
        val caja = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val fTitulo = campo("Título", editar?.titulo ?: limpiarTitulo(web.title ?: ""))
        val fUrl = campo("Dirección", url0)
        val fEtiquetas = campo("Etiquetas (separadas por coma)", editar?.etiquetas?.joinToString(", ") ?: "")
        val grupo = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val cats = listOf("pelicula" to "Película", "serie" to "Serie", "canal" to "Canal")
        val botones = cats.map { (k, n) -> RadioButton(this).apply { text = n; setTextColor(Color.WHITE); tag = k; id = View.generateViewId() } }
        botones.forEach { grupo.addView(it) }
        (botones.firstOrNull { it.tag == (editar?.categoria ?: "pelicula") } ?: botones[0]).isChecked = true
        caja.addView(fTitulo); caja.addView(fUrl)
        caja.addView(texto("Categoría", 12f, 0xAAFFFFFF.toInt()).apply { setPadding(0, dp(8), 0, 0) })
        caja.addView(grupo); caja.addView(fEtiquetas)
        dialogo().setTitle(if (editar == null) "Guardar marcador" else "Editar marcador").setView(ScrollView(this).apply { addView(caja) })
            .setPositiveButton("Guardar") { _, _ ->
                val titulo = fTitulo.text.toString().trim().ifEmpty { Uri.parse(fUrl.text.toString()).host ?: "Sin título" }
                val url = fUrl.text.toString().trim()
                if (!url.startsWith("http")) return@setPositiveButton
                val cat = botones.firstOrNull { it.isChecked }?.tag as? String ?: "pelicula"
                val etiquetas = fEtiquetas.text.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (editar == null) marcadores.agregar(titulo, url, cat, etiquetas)
                else marcadores.actualizar(editar.copy(titulo = titulo, url = url, categoria = cat, etiquetas = etiquetas,
                    estado = if (url != editar.url) "pendiente" else editar.estado, historial = false))
                android.widget.Toast.makeText(this, "Guardado", android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun dialogoLista() {
        val caja = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(8)) }
        val filtro = campo("Filtrar por título o etiqueta", "")
        val lista = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var dlg: AlertDialog? = null
        fun pintar() {
            lista.removeAllViews()
            val res = marcadores.buscar(filtro.text.toString())
            if (res.isEmpty()) lista.addView(texto("No hay nada guardado todavía. Usá ★ → «Guardar esta página».", 12f, 0xAAFFFFFF.toInt()))
            for (e in res) {
                val fila = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    isFocusable = true; isClickable = true
                    setOnClickListener { dlg?.dismiss(); abrirEntrada(e) }
                    setOnLongClickListener { dlg?.dismiss(); opcionesEntrada(e); true }
                }
                fila.addView(texto((if (e.historial) "🕘 " else "★ ") + e.titulo, 14f, negrita = true))
                fila.addView(texto(nombreEstado(e.estado) + "  ·  " + nombreCategoria(e.categoria) + "  ·  " + (Uri.parse(e.url).host ?: ""), 11f, colorEstado(e.estado)))
                lista.addView(fila)
            }
        }
        filtro.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { pintar() }
        })
        caja.addView(filtro)
        caja.addView(texto("Tocá para abrir · mantené apretado para editar, marcar o borrar", 11f, 0x88FFFFFF.toInt()).apply { setPadding(0, dp(4), 0, dp(6)) })
        caja.addView(ScrollView(this).apply { addView(lista) }, LinearLayout.LayoutParams(-1, dp(360)))
        pintar()
        dlg = dialogo().setTitle("Mis marcadores e historial").setView(caja)
            .setNeutralButton("Borrar historial") { _, _ -> marcadores.borrarHistorial() }
            .setNegativeButton("Cerrar", null).show()
    }

    private fun opcionesEntrada(e: MarcadoresLocales.Entrada) {
        ocultarSugerencias()
        val opciones = arrayOf("Abrir", if (e.historial) "Guardar como marcador" else "Editar", "Marcar como verificado", "Marcar como caído", "Borrar")
        dialogo().setTitle(e.titulo).setItems(opciones) { _, i ->
            when (i) {
                0 -> abrirEntrada(e)
                1 -> dialogoGuardar(e)
                2 -> marcadores.marcar(e.id, "verificado")
                3 -> marcadores.marcar(e.id, "caido")
                else -> marcadores.borrar(e.id)
            }
        }.show()
    }

    private fun dialogoDominios() {
        val caja = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val grupo = RadioGroup(this)
        val modos = listOf("off" to "Desactivado", "priorizar" to "Priorizar mis dominios", "solo" to "Solo mis dominios")
        val botones = modos.map { (k, n) -> RadioButton(this).apply { text = n; setTextColor(Color.WHITE); tag = k; id = View.generateViewId() } }
        botones.forEach { grupo.addView(it) }
        (botones.firstOrNull { it.tag == marcadores.modoLista() } ?: botones[0]).isChecked = true
        val fDominios = campo("Un dominio por línea (ej. misitio.com)", marcadores.dominiosPermitidos().joinToString("\n"), varias = true)
        val cHist = CheckBox(this).apply {
            text = "Guardar historial de navegación en el teléfono"
            setTextColor(Color.WHITE); isChecked = marcadores.guardaHistorial()
        }
        caja.addView(texto("Dominios permitidos", 12f, 0xAAFFFFFF.toInt()))
        caja.addView(grupo)
        caja.addView(fDominios)
        caja.addView(texto("«Priorizar» los pone primero al buscar. «Solo» oculta el resto y no deja abrir otros sitios.", 11f, 0x88FFFFFF.toInt()).apply { setPadding(0, dp(4), 0, dp(8)) })
        caja.addView(cHist)
        dialogo().setTitle("Dominios permitidos y ajustes").setView(ScrollView(this).apply { addView(caja) })
            .setPositiveButton("Guardar") { _, _ ->
                marcadores.setModoLista(botones.firstOrNull { it.isChecked }?.tag as? String ?: "off")
                marcadores.setDominiosPermitidos(fDominios.text.toString())
                marcadores.setGuardaHistorial(cHist.isChecked)
                if (!cHist.isChecked) marcadores.borrarHistorial()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    override fun onPause() { super.onPause(); web.onPause() }
    override fun onResume() { super.onResume(); web.onResume() }

    override fun onDestroy() {
        manejador.removeCallbacksAndMessages(null)
        ventana?.let { cerrarVentana(it) }
        try { scriptPc?.remove() } catch (e: Throwable) { }
        borrarRastros()
        try { web.stopLoading(); web.destroy() } catch (e: Throwable) { }
        super.onDestroy()
    }

    companion object {
        /** Dónde se inicia sesión con otra cuenta: sus ventanas sí se abren. */
        val DOMINIOS_LOGIN = listOf(
            "facebook.com", "fb.com", "messenger.com", "accounts.google.com", "google.com",
            "appleid.apple.com", "apple.com", "login.live.com", "login.microsoftonline.com", "microsoft.com",
            "x.com", "twitter.com", "discord.com", "github.com", "trakt.tv", "instagram.com",
        )
        const val UA_PC = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        /** Lo que hay en la página: enlaces de video (en etiquetas y en el código) y reproductores (iframe). */
        const val JS_PAGINA = """(function(){try{var o={m:[],f:[]},v={};
var add=function(s){if(s&&!v[s]){v[s]=1;o.m.push(s);}};
document.querySelectorAll('video,source,audio').forEach(function(e){var s=e.currentSrc||e.src;if(s&&/^https?:/i.test(s))add(s);});
var re=/https?:\\?\/\\?\/[^"'\s<>()\[\]{}|^`]+?\.(?:m3u8|mpd|ts|mp4|mkv|webm|flv|m3u)(?:\?[^"'\s<>()\[\]{}|^`]*)?/gi;
var h=document.documentElement?document.documentElement.outerHTML:'',x,n=0;while((x=re.exec(h))&&n<150){add(x[0]);n++;}
document.querySelectorAll('iframe,embed[src],object[data]').forEach(function(f){var s=f.src||f.getAttribute('data')||'';if(!/^https?:/i.test(s))return;var r=f.getBoundingClientRect();o.f.push({u:s,w:Math.round(r.width),h:Math.round(r.height)});});
return JSON.stringify(o);}catch(e){return '{"m":[],"f":[]}';}})()"""

        /** Modo escritorio: lo que una página mira para saber si es un teléfono. */
        const val JS_PC = """(function(){try{
var d=function(o,k,v){try{Object.defineProperty(o,k,{get:function(){return v},configurable:true});}catch(e){}};
d(Navigator.prototype,'platform','Win32');d(Navigator.prototype,'maxTouchPoints',0);d(Navigator.prototype,'vendor','Google Inc.');
var marcas=[{brand:'Google Chrome',version:'131'},{brand:'Chromium',version:'131'},{brand:'Not_A Brand',version:'24'}];
d(Navigator.prototype,'userAgentData',{brands:marcas,mobile:false,platform:'Windows',
 getHighEntropyValues:function(){return Promise.resolve({brands:marcas,mobile:false,platform:'Windows',platformVersion:'10.0.0',architecture:'x86',bitness:'64',model:'',uaFullVersion:'131.0.6778.86',fullVersionList:marcas});},
 toJSON:function(){return {brands:marcas,mobile:false,platform:'Windows'};}});
d(Screen.prototype,'width',1920);d(Screen.prototype,'height',1080);d(Screen.prototype,'availWidth',1920);d(Screen.prototype,'availHeight',1040);
d(Screen.prototype,'colorDepth',24);d(window,'devicePixelRatio',1);d(window,'orientation',undefined);
try{delete Window.prototype.ontouchstart;}catch(e){}try{delete window.ontouchstart;}catch(e){}
try{delete Document.prototype.ontouchstart;}catch(e){}try{window.TouchEvent=undefined;}catch(e){}
var mm=window.matchMedia.bind(window);
window.matchMedia=function(q){var t=String(q);var falso=/(pointer\s*:\s*coarse|hover\s*:\s*none|any-pointer\s*:\s*coarse|any-hover\s*:\s*none|orientation\s*:\s*portrait)/i.test(t);
 var cierto=/(pointer\s*:\s*fine|hover\s*:\s*hover|any-pointer\s*:\s*fine|any-hover\s*:\s*hover|orientation\s*:\s*landscape)/i.test(t);
 if(!falso&&!cierto)return mm(q);
 return {matches:cierto,media:t,onchange:null,addListener:function(){},removeListener:function(){},addEventListener:function(){},removeEventListener:function(){},dispatchEvent:function(){return false;}};};
var vp=function(){try{var m=document.querySelector('meta[name="viewport"]');if(m)m.setAttribute('content','width=1280');else if(document.head){m=document.createElement('meta');m.name='viewport';m.content='width=1280';document.head.appendChild(m);}}catch(e){}};
vp();document.addEventListener('DOMContentLoaded',vp);
}catch(e){}})();"""

        const val JS_VIDEOS = "(function(){try{var out=[];document.querySelectorAll('video,source').forEach(function(v){var s=v.currentSrc||v.src;if(s&&/^https?:/i.test(s))out.push(s);});return out.join('\\n');}catch(e){return '';}})()"
    }
}
