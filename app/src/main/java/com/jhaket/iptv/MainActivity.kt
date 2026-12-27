package com.jhaket.iptv

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.app.UiModeManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * App JhaKet IPTV.
 *
 * El APK lleva sólo un cargador (assets/index.html) que baja la versión actual de JhaKet
 * desde el servidor y la ejecuta. Así la app se actualiza sola, sin reinstalar el APK.
 *
 * Protección contra anuncios de los reproductores de páginas web (código iframe):
 *  - Ninguna página puede reemplazar la app navegando la ventana principal a otro sitio
 *    (eso era lo que "reiniciaba" la app al volver de un anuncio).
 *  - Las ventanas nuevas que abre una página (los anuncios emergentes) se descartan sin
 *    mostrarse. Sólo se dejan pasar, al navegador, los enlaces propios de JhaKet.
 *  - Los "intent://" sólo se aceptan para abrir VLC o MX Player (o instalarlos), que es
 *    lo que usa JhaKet; los de los anuncios (Play Store, otras apps) se ignoran.
 */
class MainActivity : Activity() {

    private lateinit var web: WebView
    /** Fuentes propias por identificador (catálogo guardado en el teléfono). */
    private lateinit var fuentes: FuentesPropias

    /** Pedido de archivo en curso (botones "Elegir archivo" de la página). */
    private var subida: ValueCallback<Array<Uri>>? = null
    private val pedidoArchivo = 4207
    private val pedidoReproductor = 4300
    private val pedidoNavegador = 4310

    /** true mientras se está reproduciendo un contenido: ahí sí se ocultan las barras. */
    @Volatile private var reproduciendo = false

    /** Pantalla completa pedida por una página (el reproductor de un código iframe). */
    private var vistaCompleta: android.view.View? = null
    private var avisoCompleta: WebChromeClient.CustomViewCallback? = null

    // Ventana flotante y control en la barra para los reproductores web (código iframe)
    private val manejador = Handler(Looper.getMainLooper())
    private var esTv = false
    private var control: ControlMedia? = null
    private var webMedia = false          // hay un reproductor web abierto
    private var webPausado = false
    private var receptorAcompanante: android.content.BroadcastReceiver? = null
    private var webTitulo = ""
    private var enPip = false
    private var entrandoPip = false
    private var detenido = false
    private var clavePip = ""

    companion object {
        const val APP_HOST = "appassets.androidplatform.net"
        const val APP_URL = "https://$APP_HOST/assets/index.html"

        /** Se carga en cada página e iframe: pausa los videos que andan y después sigue sólo esos. */
        const val SCRIPT_MEDIA = "(function(){if(window.__jkMedia)return;" +
            "function aplicar(a){try{document.querySelectorAll('video,audio').forEach(function(v){try{" +
            "if(a==='pause'){if(!v.paused){v.pause();v.__jkP=1;}}else if(v.__jkP){v.__jkP=0;var p=v.play();if(p&&p.catch)p.catch(function(){});}" +
            "}catch(e){}});}catch(e){}" +
            "try{for(var i=0;i<window.frames.length;i++){try{window.frames[i].postMessage({__jkMedia:a},'*');}catch(e){}}}catch(e){}}" +
            "window.__jkMedia=aplicar;" +
            "window.addEventListener('message',function(e){var d=e.data;if(d&&typeof d==='object'&&d.__jkMedia)aplicar(d.__jkMedia);},true);})()"

        /** Saca el puente AndroidApp de todo marco que no sea la página de JhaKet. */
        // Se mira el origen real del marco (window.origin): los marcos que arma la propia
        // JhaKet (el modo TV y TV táctil, con srcdoc) dicen "null" en location.origin
        // aunque son de JhaKet, y ahí el puente tiene que quedar.
        const val SCRIPT_PUENTE = "(function(){try{var o=window.origin;" +
            "if(!o||o==='null'){try{o=window.parent!==window?window.parent.origin:o;}catch(e){o='null';}}" +
            "if(o!=='https://$APP_HOST'){" +
            "try{delete window.AndroidApp;}catch(e){}" +
            "try{if(window.AndroidApp)Object.defineProperty(window,'AndroidApp',{value:undefined,writable:false,configurable:false});}catch(e){}" +
            "}}catch(e){}})()"

        /** ¿Hay un reproductor web abierto? Devuelve {a, t} (abierto y título). */
        const val JS_ESTADO = "(function(){try{var d=document.documentElement,b=document.body;" +
            "var e=d.classList.contains('emb-on'),p=!!(b&&b.classList.contains('playing'));" +
            "var t=document.querySelector('#embedView .emb-t');" +
            "return JSON.stringify({a:e||p,t:t?t.textContent:''});}catch(x){return '';}})()"

        /** Ventana flotante: se esconde la barra de arriba del reproductor web y se deshace el giro. */
        const val JS_PIP = "(function(on){var s=document.getElementById('jk-pip-css');if(!s){s=document.createElement('style');s.id='jk-pip-css';" +
            "s.textContent='html.jk-pip #embedView .emb-top{display:none!important}" +
            "html.jk-pip #embedView.girado{inset:0!important;top:0!important;left:0!important;width:100%!important;height:100%!important;transform:none!important}" +
            "html.jk-pip .toast,html.jk-pip #toast{display:none!important}';" +
            "(document.head||document.documentElement).appendChild(s);}document.documentElement.classList.toggle('jk-pip',on);})"

        /** Reproductores externos que JhaKet puede abrir. */
        val REPRODUCTORES = setOf(
            "org.videolan.vlc",
            "com.mxtech.videoplayer.ad",
            "com.mxtech.videoplayer.pro",
        )

        /** Sitios que sí se pueden abrir en el navegador cuando los pide la app. */
        val SITIOS_PROPIOS = listOf(
            "jhaketiptv.floot.app",
            "play.google.com",
            "videolan.org",
            "mx.j2inter.com",
        )

        fun esSitioPropio(host: String?): Boolean {
            val h = (host ?: "").lowercase()
            return SITIOS_PROPIOS.any { h == it || h.endsWith(".$it") }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // La pantalla no se apaga mientras la app está abierta.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web = WebView(this)
        setContentView(web)
        esTv = Pantalla.esTv(this)
        // En cada página y en cada iframe: pausar y seguir los videos desde la barra de notificaciones.
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                WebViewCompat.addDocumentStartJavaScript(web, SCRIPT_MEDIA, setOf("*"))
        } catch (e: Throwable) { }
        // Seguridad: el puente con la app (AndroidApp) queda sólo para la página de JhaKet.
        // Android lo pone también en los iframes de los reproductores de otras páginas;
        // ahí se borra antes de que corra su código, así no pueden usarlo.
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                WebViewCompat.addDocumentStartJavaScript(web, SCRIPT_PUENTE, setOf("*"))
        } catch (e: Throwable) { }
        if (!esTv) control = ControlMedia(this, 4712, object : ControlMedia.Acciones {
            override fun reproducir() { medioWeb("play"); webPausado = false; refrescarWeb() }
            override fun pausar() { medioWeb("pause"); webPausado = true; refrescarWeb() }
            override fun cerrar() { cerrarReproductorWeb() }
        })
        manejador.post(revisarWeb)
        // Modo acompañante: órdenes del celular vinculado cuando no hay reproductor nativo
        // abierto (el reproductor web o la pantalla principal).
        receptorAcompanante = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: Intent) {
                when (i.getStringExtra("cmd")) {
                    "play" -> if (webMedia) { medioWeb("play"); webPausado = false }
                    "pausa" -> if (webMedia) { medioWeb("pause"); webPausado = true }
                    "alternar" -> if (webMedia) { medioWeb(if (webPausado) "play" else "pause"); webPausado = !webPausado }
                    "cerrar", "atras" -> web.evaluateJavascript("window.jhaketBack && window.jhaketBack()", null)
                }
            }
        }
        try {
            val f = android.content.IntentFilter(Acompanante.ACCION)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receptorAcompanante, f, android.content.Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(receptorAcompanante, f)
        } catch (e: Throwable) { receptorAcompanante = null }

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            // Muchas listas M3U sirven los canales por http aunque la página sea https.
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            // Las ventanas nuevas pasan por onCreateWindow, donde se descartan los anuncios.
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            // Tamaño de letra elegido en Personalizar JhaKet.
            textZoom = Personalizar.letra(this@MainActivity)
        }
        WebView.setWebContentsDebuggingEnabled(false)

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView, request: WebResourceRequest
            ): WebResourceResponse? = loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                decidirNavegacion(request.url, request.isForMainFrame)

            @Deprecated("Android 6 o anterior")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                decidirNavegacion(Uri.parse(url), true)
        }

        web.webChromeClient = object : WebChromeClient() {
            /* Muchos reproductores web piden pantalla completa al darle play. Sin esto el
               pedido se perdía y el video no arrancaba (sobre todo en el TV). */
            override fun onShowCustomView(view: android.view.View, callback: CustomViewCallback) {
                if (vistaCompleta != null) { callback.onCustomViewHidden(); return }
                vistaCompleta = view
                avisoCompleta = callback
                (window.decorView as android.widget.FrameLayout).addView(
                    view, android.widget.FrameLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                view.setBackgroundColor(android.graphics.Color.BLACK)
                reproduciendo = true
                hideSystemBars()
            }

            override fun onHideCustomView() { salirDePantallaCompleta() }

            /* "Elegir archivo" de la página (fondos, videos, listas M3U, HTML de la app):
               se abre el selector de archivos del teléfono. Sin esto el botón no hace nada. */
            override fun onShowFileChooser(
                view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                subida?.onReceiveValue(null)
                subida = callback
                // accept="image/*,video/mp4" llega como uno o varios textos; las extensiones
                // (".m3u") no sirven para el selector y se ignoran.
                val tipos = params.acceptTypes
                    .flatMap { it.split(",") }
                    .map { it.trim().lowercase() }
                    .filter { it.contains("/") }
                    .distinct()
                val elegir = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
                if (tipos.size == 1) {
                    elegir.type = tipos[0]
                } else {
                    elegir.type = "*/*"
                    if (tipos.isNotEmpty()) elegir.putExtra(Intent.EXTRA_MIME_TYPES, tipos.toTypedArray())
                }
                if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) elegir.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent.createChooser(elegir, "Elegir archivo"), pedidoArchivo)
                    true
                } catch (e: ActivityNotFoundException) {
                    subida = null
                    callback.onReceiveValue(null)
                    false
                }
            }

            /* Una página quiere abrir una ventana nueva. Se le da una ventana "de mentira"
               que nunca se muestra: si el destino es un sitio propio de JhaKet (el panel
               web, la tienda para instalar VLC) y lo pidió el usuario, se abre en el
               navegador; cualquier otra cosa (anuncios) se descarta. */
            override fun onCreateWindow(
                view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message
            ): Boolean {
                val trampa = WebView(this@MainActivity)
                trampa.webViewClient = object : WebViewClient() {
                    private var resuelto = false
                    private fun resolver(uri: Uri?) {
                        if (resuelto || uri == null) return
                        resuelto = true
                        val esWeb = uri.scheme == "http" || uri.scheme == "https"
                        if (isUserGesture && esWeb && esSitioPropio(uri.host)) abrirAfuera(uri)
                        trampa.post { trampa.stopLoading(); trampa.destroy() }
                    }
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                        resolver(r.url); return true
                    }
                    @Deprecated("Android 6 o anterior")
                    override fun shouldOverrideUrlLoading(v: WebView, url: String): Boolean {
                        resolver(Uri.parse(url)); return true
                    }
                    override fun onPageStarted(v: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                        if (url != null && url != "about:blank") { resolver(Uri.parse(url)); v.stopLoading() }
                    }
                }
                val transport = resultMsg.obj as WebView.WebViewTransport
                transport.webView = trampa
                resultMsg.sendToTarget()
                return true
            }
        }

        abrirPendiente = urlDeInicio(intent)
        fuentes = FuentesPropias(this, web)
        web.addJavascriptInterface(Bridge(), "AndroidApp")
        web.loadUrl(APP_URL)

        hideSystemBars()

        // Notificaciones del administrador: canal, permiso (Android 13+) y revisión periódica.
        Avisos.crearCanal(this)
        Avisos.programar(this)
        Push.iniciar(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    /**
     * Qué hacer cuando la ventana principal intenta ir a otro lado.
     * Devuelve true cuando la navegación se frena (la app se queda donde está).
     */
    private fun decidirNavegacion(uri: Uri, ventanaPrincipal: Boolean): Boolean {
        val esquema = (uri.scheme ?: "").lowercase()

        // La propia app (el cargador): siempre.
        if ((esquema == "https" || esquema == "http") && uri.host == APP_HOST) return false
        if (esquema == "about" || esquema == "data" || esquema == "blob") return false

        // VLC / MX Player, o la tienda para instalarlos.
        if (esquema == "intent") {
            abrirIntent(uri.toString())
            return true
        }
        if (esquema == "market") {
            val id = uri.getQueryParameter("id")
            if (id != null && id in REPRODUCTORES) abrirAfuera(uri)
            return true
        }

        // Un marco interno (el reproductor de una página) puede navegar dentro de su marco.
        if (!ventanaPrincipal) return false

        // La ventana principal no se va nunca a otro sitio: así un anuncio no puede
        // reemplazar la app. Los sitios propios se abren en el navegador.
        if ((esquema == "http" || esquema == "https") && esSitioPropio(uri.host)) abrirAfuera(uri)
        return true
    }

    /** intent:// de JhaKet: sólo para VLC, MX Player o instalarlos desde la tienda. */
    private fun abrirIntent(texto: String) {
        val intent = try {
            Intent.parseUri(texto, Intent.URI_INTENT_SCHEME)
        } catch (e: Exception) {
            return
        }
        val pkg = intent.`package`
        val esReproductor = pkg != null && pkg in REPRODUCTORES
        val idTienda = intent.data?.getQueryParameter("id")
        val instalarReproductor = pkg == "com.android.vending" && idTienda != null && idTienda in REPRODUCTORES
        if (!esReproductor && !instalarReproductor) return   // de un anuncio: se ignora

        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            // No está instalado: se abre la página para bajarlo.
            val fallback = intent.getStringExtra("browser_fallback_url")
            if (fallback != null) {
                val f = Uri.parse(fallback)
                if (esSitioPropio(f.host)) abrirAfuera(f)
            }
        } catch (e: SecurityException) {
            // nada
        }
    }

    private fun abrirAfuera(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            // sin navegador o tienda: nada
        }
    }

    /** Puente que la página usa para tocar cosas del teléfono. */
    inner class Bridge {
        /** "Mi lista": baja una lista M3U (o la de una cuenta Xtream) directo desde el teléfono,
            sin pasar por el servidor de JhaKet. Devuelve el texto o "ERR:<motivo>". Corre en el hilo
            del puente (no en el principal), así que puede usar la red. */
        @JavascriptInterface
        fun descargarLista(url: String?): String {
            val u = (url ?: "").trim()
            if (!u.startsWith("http://") && !u.startsWith("https://")) return "ERR:la dirección tiene que empezar con http:// o https://"
            var con: java.net.HttpURLConnection? = null
            return try {
                var destino = java.net.URL(u)
                var saltos = 0
                while (true) {
                    con = (destino.openConnection() as java.net.HttpURLConnection).apply {
                        connectTimeout = 20000; readTimeout = 60000
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) JhaKet")
                        setRequestProperty("Accept", "*/*")
                    }
                    val code = con.responseCode
                    if (code in 300..399 && saltos < 5) {
                        val loc = con.getHeaderField("Location") ?: break
                        destino = java.net.URL(destino, loc); saltos++; con.disconnect(); continue
                    }
                    if (code !in 200..299) return "ERR:el servidor respondió $code"
                    break
                }
                val c = con!!
                val out = java.io.ByteArrayOutputStream()
                c.inputStream.use { ins ->
                    val buf = ByteArray(64 * 1024); var total = 0L
                    while (true) {
                        val n = ins.read(buf); if (n < 0) break
                        total += n; if (total > 80L * 1024 * 1024) return "ERR:la lista es demasiado grande (más de 80 MB)"
                        out.write(buf, 0, n)
                    }
                }
                out.toString("UTF-8")
            } catch (e: java.net.UnknownHostException) { "ERR:no se encontró el servidor (revisá la dirección)"
            } catch (e: java.net.SocketTimeoutException) { "ERR:el servidor no respondió a tiempo"
            } catch (e: Throwable) { "ERR:" + (e.message ?: e.javaClass.simpleName)
            } finally { try { con?.disconnect() } catch (e: Throwable) {} }
        }

        /** Armador de listas M3U: guarda el texto como archivo en Descargas/JhaKet. Devuelve dónde quedó o "error". */
        @JavascriptInterface
        fun guardarArchivo(nombre: String?, contenido: String?): String {
            val n = (nombre ?: "").replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifEmpty { "lista.m3u" }
            val bytes = (contenido ?: "").toByteArray(Charsets.UTF_8)
            if (bytes.size > 20_000_000) return "error"
            return try {
                if (Build.VERSION.SDK_INT >= 29) {
                    val v = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, n)
                        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "audio/x-mpegurl")
                        put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/JhaKet")
                    }
                    val uri = contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return "error"
                    val os = contentResolver.openOutputStream(uri) ?: return "error"
                    os.use { it.write(bytes) }
                    "Descargas/JhaKet/$n"
                } else {
                    val dir = getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: filesDir
                    dir.mkdirs()
                    val f = java.io.File(dir, n)
                    f.writeBytes(bytes)
                    f.absolutePath
                }
            } catch (e: Throwable) { "error" }
        }

        /** Fuentes propias: identificador → enlaces (ver FuentesPropias). */
        @JavascriptInterface
        fun buscarFuentes(payloadJson: String) = fuentes.buscarFuentes(payloadJson)

        @JavascriptInterface
        fun setCatalogoPropio(json: String) = fuentes.setCatalogoPropio(json)

        /** Brillo real de la pantalla, 0.05 a 1.0. Solo afecta a esta app. */
        @JavascriptInterface
        fun setBrightness(value: Float) {
            runOnUiThread {
                val lp = window.attributes
                lp.screenBrightness = value.coerceIn(0.05f, 1.0f)
                window.attributes = lp
            }
        }

        /** La página pasa la sesión del usuario ("" al cerrar sesión) para buscar avisos. */
        @JavascriptInterface
        fun setSession(token: String?) {
            Avisos.guardarSesion(applicationContext, token ?: "")
        }

        /** La página avisa cuando abre o cierra el reproductor. Fuera del reproductor
            se ve la barra de navegación de Android; al reproducir, pantalla completa. */
        @JavascriptInterface
        fun setPlaying(playing: Boolean) {
            runOnUiThread {
                if (reproduciendo != playing) {
                    reproduciendo = playing
                    hideSystemBars()
                }
            }
        }

        /** Para que la página sepa que corre dentro de esta app (con la protección nativa). */
        @JavascriptInterface
        fun nativo(): Boolean = true

        /** "Salir" del cartel de confirmación: cierra la app de verdad (no queda abierta atrás). */
        @JavascriptInterface
        fun salir() {
            runOnUiThread {
                try { finishAndRemoveTask() } catch (e: Exception) { finish() }
            }
        }

        /** Si la app corre en un televisor (Android TV / Google TV). */
        /** La app sabe juntar las señales repetidas de un canal (reproductor con "Señales"). */
        @JavascriptInterface
        fun agrupar(): Boolean = true

        /** Personalizar JhaKet: ícono de la app y tamaño de letra. */
        @JavascriptInterface
        fun getIcono(): String = Personalizar.iconoActual(applicationContext)

        @JavascriptInterface
        fun setIcono(n: String?) { Personalizar.elegirIcono(applicationContext, n ?: "clasico") }

        @JavascriptInterface
        fun getLetra(): Int = Personalizar.letra(applicationContext)

        @JavascriptInterface
        fun setLetra(pct: Int) {
            val v = Personalizar.guardarLetra(applicationContext, pct)
            runOnUiThread { web.settings.textZoom = v }
        }

        /** DNS seguro del reproductor: "" (normal), "cloudflare" o "quad9". */
        @JavascriptInterface
        fun getDns(): String = DnsSeguro.elegido(applicationContext)

        @JavascriptInterface
        fun setDns(v: String?) { DnsSeguro.elegir(applicationContext, v ?: "") }

        /** Lista de "Continuar viendo" para la fila del inicio de Android TV. */
        @JavascriptInterface
        fun inicioTv(json: String?) {
            if (!json.isNullOrEmpty()) InicioTv.publicar(applicationContext, json)
        }

        /** Contenido elegido desde el inicio de la tele al abrir la app ("" si no hay). */
        @JavascriptInterface
        fun pendienteInicio(): String {
            val u = abrirPendiente ?: ""
            abrirPendiente = null
            return u
        }

        /** "Seguir en la barra": tarjeta del partido en vivo en las notificaciones. */
        @JavascriptInterface
        fun seguirPartido(id: String?, fecha: String?, tz: String?) {
            if (id.isNullOrEmpty()) return
            PartidoEnVivo.seguir(applicationContext, id, fecha ?: "", tz ?: "")
        }

        @JavascriptInterface
        fun esTv(): Boolean = Pantalla.esTv(applicationContext)

        /** Tipo de pantalla elegido a mano: "" (automático), "tv" o "celular". */
        @JavascriptInterface
        fun getModoPantalla(): String = Pantalla.elegido(applicationContext)

        /** ¿El equipo solo dice que es una tele (sin la elección a mano)? */
        @JavascriptInterface
        fun teleDetectada(): Boolean = Pantalla.detectado(applicationContext)

        /** Cambia el tipo de pantalla y vuelve a abrir la app para aplicarlo. */
        @JavascriptInterface
        fun setModoPantalla(v: String?) {
            Pantalla.elegir(applicationContext, v ?: "")
            runOnUiThread { try { recreate() } catch (e: Exception) { } }
        }

        /** Abre el reproductor nativo (ExoPlayer + VLC). datos: {items:[{u,n,live}], index, start, ua} */
        @JavascriptInterface
        fun playNative(datos: String?) {
            runOnUiThread {
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(this@MainActivity, PlayerActivity::class.java).putExtra("datos", datos ?: "{}"), pedidoReproductor)
                } catch (e: Exception) { }
            }
        }

        /** Esta app sabe buscar el stream de una página (canales de página y navegador privado). */
        @JavascriptInterface
        fun detector(): Boolean = true

        /** Navegador privado para buscar canales (lo ofrece sólo el panel del administrador).
            Al volver llama a window.jhaketDesdeNavegador({tipo, url, titulo, h}). */
        @JavascriptInterface
        fun abrirNavegador(url: String?) {
            runOnUiThread {
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(this@MainActivity, NavegadorActivity::class.java).putExtra("url", url ?: ""), pedidoNavegador)
                } catch (e: Exception) { }
            }
        }

        /** Administrador: lista de canales para revisar cada 6 horas con la app cerrada
            ({"lista":[{"n":"…","u":"…"}]}, o "" para apagarlo). Sin servidor. */
        @JavascriptInterface
        fun vigilarCanales(json: String?) { CanalesCaidos.guardar(applicationContext, json ?: "") }

        /** Últimos canales caídos que encontró la revisión: {"at":…,"caidos":[{"n","u"}]}. */
        @JavascriptInterface
        fun canalesCaidos(): String = CanalesCaidos.estado(applicationContext)

        /** Número de versión instalada. Coincide con el número de la versión publicada en
            GitHub (v10, v11…): así la página sabe si hay una más nueva para descargar. */
        @JavascriptInterface
        fun version(): Int = try {
            val info = packageManager.getPackageInfo(packageName, 0)
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode
        } catch (e: Exception) { 0 }
    }

    /**
     * Botón atrás (teléfono y control del TV): primero cierra lo que haya abierto
     * adentro de JhaKet (reproductor, ficha, ventanas); recién al final sale de la app.
     */
    @Deprecated("Se mantiene por compatibilidad con Android viejo")
    private fun salirDePantallaCompleta() {
        val v = vistaCompleta ?: return
        (window.decorView as android.widget.FrameLayout).removeView(v)
        vistaCompleta = null
        try { avisoCompleta?.onCustomViewHidden() } catch (e: Exception) { }
        avisoCompleta = null
        hideSystemBars()
    }

    override fun onBackPressed() {
        // Primero se sale de la pantalla completa de la página, si la hay.
        if (vistaCompleta != null) { salirDePantallaCompleta(); return }
        // JhaKet decide qué cierra cada Atrás (ventana, reproductor, ficha…) y, con nada
        // abierto, muestra "¿Querés salir de JhaKet?". Ya no se usa el historial de la
        // página: quedaba lleno de pasos y Atrás nunca llegaba a salir.
        web.evaluateJavascript("(window.jhaketBack && window.jhaketBack()) ? 1 : 0") { r ->
            if (r?.trim() == "1") return@evaluateJavascript
            try { finishAndRemoveTask() } catch (e: Exception) { finish() }
        }
    }

    /**
     * Botones del control remoto que el visor web no le pasa bien a la página (colores,
     * Canal +/−, Info, Guía, Menú…): se le mandan con un nombre fijo, así se pueden elegir
     * como "Botón para actualizar" en Configuración.
     */
    private val teclasRemoto = mapOf(
        KeyEvent.KEYCODE_PROG_RED to "ColorF0Red",
        KeyEvent.KEYCODE_PROG_GREEN to "ColorF1Green",
        KeyEvent.KEYCODE_PROG_YELLOW to "ColorF2Yellow",
        KeyEvent.KEYCODE_PROG_BLUE to "ColorF3Blue",
        KeyEvent.KEYCODE_CHANNEL_UP to "ChannelUp",
        KeyEvent.KEYCODE_CHANNEL_DOWN to "ChannelDown",
        KeyEvent.KEYCODE_INFO to "Info",
        KeyEvent.KEYCODE_GUIDE to "Guide",
        KeyEvent.KEYCODE_MENU to "ContextMenu",
        KeyEvent.KEYCODE_BOOKMARK to "Bookmark",
        KeyEvent.KEYCODE_CAPTIONS to "Subtitle",
        KeyEvent.KEYCODE_LAST_CHANNEL to "LastChannel",
        KeyEvent.KEYCODE_DVR to "DVR",
        KeyEvent.KEYCODE_MEDIA_STOP to "MediaStop",
        KeyEvent.KEYCODE_MEDIA_NEXT to "MediaTrackNext",
        KeyEvent.KEYCODE_MEDIA_PREVIOUS to "MediaTrackPrevious",
        KeyEvent.KEYCODE_MEDIA_REWIND to "MediaRewind",
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD to "MediaFastForward",
        KeyEvent.KEYCODE_MEDIA_RECORD to "MediaRecord",
        KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK to "MediaAudioTrack",
        KeyEvent.KEYCODE_ZOOM_IN to "ZoomIn",
        KeyEvent.KEYCODE_ZOOM_OUT to "ZoomOut",
    )

    /** Número de tecla web de cada botón (el que usan los televisores con navegador). */
    private val codigoWeb = mapOf(
        "ColorF0Red" to 403, "ColorF1Green" to 404, "ColorF2Yellow" to 405, "ColorF3Blue" to 406,
        "ChannelUp" to 427, "ChannelDown" to 428, "ContextMenu" to 93, "Info" to 457, "Guide" to 458,
    )

    private fun teclaAPagina(nombre: String) {
        val k = org.json.JSONObject.quote(nombre)
        val c = codigoWeb[nombre] ?: 0
        web.evaluateJavascript("(function(){try{var t=document.activeElement||document.body||document;" +
            "['keydown','keyup'].forEach(function(tipo){var e=new KeyboardEvent(tipo,{key:$k,code:$k,bubbles:true,cancelable:true});" +
            "if($c){try{Object.defineProperty(e,'keyCode',{get:function(){return $c;}});Object.defineProperty(e,'which',{get:function(){return $c;}});}catch(x){}}" +
            "t.dispatchEvent(e);});}catch(e){}})()", null)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val nombre = teclasRemoto[event.keyCode]
        if (nombre != null && vistaCompleta == null) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) teclaAPagina(nombre)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** En Android TV el control remoto manda teclas de medios que conviene reenviar. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                web.evaluateJavascript("document.getElementById('bPlay')?.click()", null); true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    /**
     * Barras del sistema:
     *  - Reproduciendo: pantalla completa (sin barra de estado ni de navegación).
     *  - Resto de la app en el celular: se ven la barra de estado (hora, batería) y la de
     *    navegación de Android, y la app se acomoda entre las dos (nada queda tapado ni
     *    queda una franja negra vacía arriba).
     *  - En la tele (y TV Box) sigue todo a pantalla completa, como siempre.
     */
    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        val completa = reproduciendo || esTv
        if (completa) window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.decorView.systemUiVisibility = if (reproduciendo) (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            ) else if (esTv) (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_FULLSCREEN
            ) else View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes      // hay que reasignar: cambiarlo en el lugar no surte efecto
            // Con la barra de estado a la vista, la app arranca debajo de ella (también debajo
            // de la cámara del frente). A pantalla completa usa toda la pantalla.
            lp.layoutInDisplayCutoutMode = if (completa)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            window.attributes = lp
        }
    }

    /** Vuelve del selector de archivos: se le pasa a la página lo que se eligió (o nada). */
    @Deprecated("Se mantiene por compatibilidad con Android viejo")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        // Vuelve del reproductor nativo: la página guarda dónde quedó (Continuar viendo).
        if (requestCode == pedidoReproductor) {
            if (data != null) {
                val url = data.getStringExtra("url")
                if (url != null) {
                    val pos = data.getDoubleExtra("pos", 0.0)
                    val dur = data.getDoubleExtra("dur", 0.0)
                    web.evaluateJavascript(
                        "window.jhaketNativoFin && window.jhaketNativoFin(" + org.json.JSONObject.quote(url) + "," + pos + "," + dur + ")", null
                    )
                }
            }
            hideSystemBars()
            return
        }
        // Vuelve del navegador privado con un stream o una página para agregar.
        if (requestCode == pedidoNavegador) {
            val r = data?.getStringExtra("resultado")
            if (resultCode == RESULT_OK && r != null) {
                web.evaluateJavascript("window.jhaketDesdeNavegador && window.jhaketDesdeNavegador($r)", null)
            }
            hideSystemBars()
            return
        }
        if (requestCode != pedidoArchivo) {
            @Suppress("DEPRECATION")
            super.onActivityResult(requestCode, resultCode, data)
            return
        }
        val cb = subida
        subida = null
        if (cb == null) return
        if (resultCode != RESULT_OK || data == null) { cb.onReceiveValue(null); return }
        val clip = data.clipData
        val elegidos: Array<Uri>? = when {
            clip != null && clip.itemCount > 0 -> Array(clip.itemCount) { clip.getItemAt(it).uri }
            data.data != null -> arrayOf(data.data!!)
            else -> null
        }
        cb.onReceiveValue(elegidos)
    }

    override fun onPause() {
        super.onPause()
        // En la ventana flotante el reproductor web sigue andando.
        val flotante = enPip || entrandoPip || (Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode)
        if (!flotante) web.onPause()
    }
    /** Contenido pedido desde la fila del inicio de Android TV (jhaket://abrir?u=…). */
    @Volatile private var abrirPendiente: String? = null

    private fun urlDeInicio(i: Intent?): String? {
        val d = i?.data ?: return null
        if (d.scheme != "jhaket" || d.host != "abrir") return null
        return d.getQueryParameter("u")?.takeIf { it.isNotEmpty() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val u = urlDeInicio(intent) ?: return
        abrirPendiente = u
        val js = org.json.JSONObject.quote(u)
        web.evaluateJavascript("(window.jkAbrirDesdeInicio && window.jkAbrirDesdeInicio($js)) ? 1 : 0") { r ->
            if (r?.trim() == "1") abrirPendiente = null
        }
    }

    override fun onResume() { super.onResume(); web.onResume(); hideSystemBars(); Avisos.revisarYa(this) }
    override fun onStart() { super.onStart(); detenido = false }
    override fun onStop() { super.onStop(); detenido = true }
    override fun onDestroy() {
        receptorAcompanante?.let { try { unregisterReceiver(it) } catch (e: Throwable) {} }
        manejador.removeCallbacksAndMessages(null)
        control?.liberar(); control = null
        if (::fuentes.isInitialized) fuentes.cerrar()
        web.destroy(); super.onDestroy()
    }

    // ============================================================
    // Reproductores web: ventana flotante y control en la barra
    // ============================================================

    private fun medioWeb(accion: String) {
        web.evaluateJavascript("$SCRIPT_MEDIA;window.__jkMedia('$accion')", null)
    }

    private fun cerrarReproductorWeb() {
        if (vistaCompleta != null) salirDePantallaCompleta()
        if (webMedia) web.evaluateJavascript("window.jhaketBack && window.jhaketBack()", null)
        webMedia = false; webPausado = false
        control?.ocultar()
        actualizarPip()
    }

    /** Cada segundo y medio: ¿hay un reproductor web abierto? (y su título) */
    private val revisarWeb = object : Runnable {
        override fun run() {
            if (!detenido) {
                web.evaluateJavascript(JS_ESTADO) { r ->
                    try {
                        val texto = org.json.JSONArray("[$r]").optString(0, "")
                        if (texto.isNotEmpty()) {
                            val o = org.json.JSONObject(texto)
                            val abierto = o.optBoolean("a") || vistaCompleta != null
                            val titulo = o.optString("t", "").trim()
                            if (abierto && (!webMedia || titulo != webTitulo)) webPausado = false
                            webMedia = abierto; webTitulo = titulo
                            refrescarWeb()
                        }
                    } catch (e: Throwable) { }
                }
            }
            manejador.postDelayed(this, 1500)
        }
    }

    private fun refrescarWeb() {
        val c = control
        if (c != null) {
            if (webMedia) {
                val abrir = PendingIntent.getActivity(this, 4712, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                c.mostrar(webTitulo.ifEmpty { "JhaKet IPTV" }, "JhaKet IPTV", null, !webPausado, 0L, 0L, false, abrir)
            } else c.ocultar()
        }
        actualizarPip()
    }

    private fun pipDisponible() = !esTv && Build.VERSION.SDK_INT >= 26 &&
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun paramsPip(): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < 26) return null
        val acciones = ArrayList<RemoteAction>()
        control?.let { c ->
            val accion = if (webPausado)
                RemoteAction(Icon.createWithResource(this, R.drawable.ic_rep_play), "Reproducir", "Reproducir", c.pi("play", 3))
            else
                RemoteAction(Icon.createWithResource(this, R.drawable.ic_rep_pausa), "Pausar", "Pausar", c.pi("pausa", 2))
            acciones.add(accion)
        }
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).setActions(acciones)
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(webMedia && !webPausado).setSeamlessResizeEnabled(true)
        return b.build()
    }

    private fun actualizarPip() {
        if (!pipDisponible()) return
        val clave = "$webMedia|$webPausado"
        if (clave == clavePip) return
        clavePip = clave
        try { paramsPip()?.let { setPictureInPictureParams(it) } } catch (e: Throwable) { }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!pipDisponible() || !webMedia || webPausado) return
        if (Build.VERSION.SDK_INT >= 26 && !isInPictureInPictureMode) {
            entrandoPip = try { paramsPip()?.let { enterPictureInPictureMode(it) } ?: false } catch (e: Throwable) { false }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        enPip = isInPictureInPictureMode
        entrandoPip = false
        // En la ventana flotante se ve sólo el reproductor (sin la barra de arriba ni el giro).
        web.evaluateJavascript(JS_PIP + "(" + enPip + ")", null)
        if (!enPip) {
            hideSystemBars()
            // Se cerró la ventana flotante con la X: se cierra el reproductor (deja de sonar).
            manejador.postDelayed({ if (detenido && !enPip) { cerrarReproductorWeb(); web.onPause() } }, 600)
        }
    }
}
