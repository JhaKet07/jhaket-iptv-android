/* ============================================================================
   JhaKet · Fuentes candidatas con fallback (módulo independiente)
   ----------------------------------------------------------------------------
   Qué hace:
     1. Modelo: normaliza cada fuente a { id, label, url, kind, priority, headers }.
     2. Gestor: recorre las fuentes por prioridad, prueba cada una con tiempo
        límite (AbortController) y anota cuáles fallaron o se pasaron de tiempo.
     3. Despacho: manda la fuente elegida a la capa nativa (reproductor propio o
        Detector si es una página) y, si el reproductor avisa que falló, pasa
        sola a la siguiente.

   No usa librerías. No toca nada de la pantalla hasta que lo llamás.
   Expone todo en window.JKFuentes. Pegalo en un <script> propio, antes de
   </body> (después del script principal, así encuentra sus funciones).

   PUNTOS DE CONEXIÓN con tu pantalla (buscá «CONECTAR» en este archivo):
     A. desdeItem(): cómo se leen las señales de un ítem (item.u, item.grp, item.srv, item.pg, item.em).
     B. ADAPTADORES: qué función abre cada tipo (hoy: abrirNativo / abrirEmbed, que viven dentro del
        script principal: hay que exponerlas en window, ver el final del archivo).
     C. Aviso de error del reproductor nativo: window.jkFuenteFallo(url, motivo).
   ========================================================================== */
(function () {
  'use strict';

  /* ---------------------------------------------------------------------------
     1. MODELO DE FUENTE
     ------------------------------------------------------------------------- */
  var KINDS = { stream: 1, page: 1 };
  var contador = 0;

  /** Devuelve una fuente limpia o null si no sirve (sin URL http/https). */
  function normalizar(raw, i) {
    if (!raw) return null;
    var url = String(raw.url || raw.u || '').trim();
    if (!/^https?:\/\//i.test(url)) return null;
    var kind = KINDS[raw.kind] ? raw.kind : (raw.pg || raw.em || raw.page ? 'page' : 'stream');
    var headers = {};
    if (raw.headers && typeof raw.headers === 'object') {
      Object.keys(raw.headers).forEach(function (k) {
        var v = raw.headers[k];
        if (v != null && v !== '') headers[k] = String(v);
      });
    }
    return {
      id: String(raw.id || ('f' + (++contador))),
      label: String(raw.label || raw.n || ('Señal ' + ((i || 0) + 1))),
      url: url,
      kind: kind,
      /* Menor número = se prueba antes. Sin dato, respeta el orden de la lista. */
      priority: isFinite(+raw.priority) ? +raw.priority : (i || 0),
      headers: headers
    };
  }

  /** Normaliza una lista, saca las repetidas (misma URL) y las ordena por prioridad. */
  function normalizarLista(lista) {
    var vistas = {}, out = [];
    (lista || []).forEach(function (raw, i) {
      var f = normalizar(raw, i);
      if (!f || vistas[f.url]) return;
      vistas[f.url] = 1;
      out.push(f);
    });
    out.sort(function (a, b) { return a.priority - b.priority; });
    return out;
  }

  /**
   * CONECTAR (A): arma las fuentes de un ítem de tu pantalla.
   * Hoy un canal agrupado trae sus señales en item.grp (cada una con .u y .n),
   * un contenido con servidores extra las trae en item.srv ({u, em}), y un canal
   * de página se marca con item.pg o item.em. Ajustalo si cambiás esos nombres.
   */
  function desdeItem(item) {
    if (!item) return [];
    var crudas = [];
    if (item.grp && item.grp.length) {
      item.grp.forEach(function (s, i) { crudas.push({ url: s.u, label: s.n, kind: (s.pg || s.em) ? 'page' : 'stream', priority: i }); });
    } else if (item.srv && item.srv.length) {
      item.srv.forEach(function (s, i) { crudas.push({ url: s.u, label: 'Servidor ' + (i + 1), kind: s.em ? 'page' : 'stream', priority: i }); });
    } else {
      crudas.push({ url: item.u, label: item.n || item.name, kind: (item.pg || item.em) ? 'page' : 'stream', priority: 0 });
    }
    return normalizarLista(crudas);
  }

  /* ---------------------------------------------------------------------------
     2. PRUEBA CON TIEMPO LÍMITE
     ------------------------------------------------------------------------- */

  /**
   * Prueba por defecto: pide los primeros bytes con fetch y corta a los `ms`.
   * Ojo: desde la pantalla, muchos servidores de video no permiten leer la respuesta
   * (CORS). Por eso se usa mode:'no-cors': si contesta algo, la fuente "responde";
   * si da error de red o se pasa del tiempo, cuenta como caída. No puede ver un 403/404.
   * Para una prueba más fina, pasá tu propia función `probar` al gestor.
   * Las páginas (kind 'page') no se prueban acá: eso lo resuelve el Detector nativo.
   */
  function probarPorDefecto(fuente, ms) {
    if (fuente.kind === 'page') return Promise.resolve({ ok: true, motivo: 'pagina' });
    /* La pantalla corre en https: el visor web bloquea las pruebas a direcciones http
       (contenido mixto). Esas no se prueban acá: van directo al reproductor nativo,
       que sí las abre. */
    if (location.protocol === 'https:' && /^http:/i.test(fuente.url)) return Promise.resolve({ ok: true, motivo: 'sin-probar' });
    var ctl = typeof AbortController === 'function' ? new AbortController() : null;
    var reloj;
    var limite = new Promise(function (res) {
      reloj = setTimeout(function () { try { ctl && ctl.abort(); } catch (e) {} res({ ok: false, motivo: 'tiempo' }); }, ms);
    });
    var pedido = fetch(fuente.url, {
      method: 'GET', mode: 'no-cors', cache: 'no-store', credentials: 'omit',
      referrerPolicy: 'no-referrer', signal: ctl ? ctl.signal : undefined
    }).then(function () {
        /* Respondió: se corta ya, para no seguir bajando video de fondo. */
        try { ctl && ctl.abort(); } catch (e) {}
        return { ok: true, motivo: 'responde' };
      })
      .catch(function (e) { return { ok: false, motivo: e && e.name === 'AbortError' ? 'tiempo' : 'red' }; });
    return Promise.race([pedido, limite]).then(function (r) { clearTimeout(reloj); return r; });
  }

  /* ---------------------------------------------------------------------------
     3. GESTOR DE FALLBACK
     ------------------------------------------------------------------------- */

  /**
   * crearGestor({ fuentes, timeoutMs, probar, alIntentar, alAgotar })
   *   fuentes    : array crudo o normalizado (se normaliza igual).
   *   timeoutMs  : tiempo máximo por prueba (por defecto 4000).
   *   probar     : function(fuente, ms) → Promise<{ok, motivo}>. Por defecto probarPorDefecto.
   *   alIntentar : function(fuente, resultado) — para mostrar "Probando Señal 2…" o registrar.
   *   alAgotar   : function(historial) — cuando ninguna anduvo.
   *
   * Devuelve un objeto con:
   *   elegir()          → Promise<fuente|null>: la primera que responde, en orden.
   *   siguiente(motivo) → Promise<fuente|null>: marca la actual como fallida y busca otra.
   *   actual()          → la fuente en uso.
   *   historial()       → [{ id, label, url, ok, motivo, ms, at }]
   *   reiniciar()       → vuelve a empezar desde la primera.
   */
  function crearGestor(op) {
    op = op || {};
    var fuentes = normalizarLista(op.fuentes);
    var ms = +op.timeoutMs > 0 ? +op.timeoutMs : 4000;
    var probar = typeof op.probar === 'function' ? op.probar : probarPorDefecto;
    var idx = -1, enUso = null, registro = [], descartadas = {};

    function anotar(f, r, t0) {
      registro.push({ id: f.id, label: f.label, url: f.url, ok: !!r.ok, motivo: r.motivo || '', ms: Date.now() - t0, at: Date.now() });
      try { op.alIntentar && op.alIntentar(f, r); } catch (e) {}
    }

    function buscarDesde(i) {
      if (i >= fuentes.length) {
        enUso = null;
        try { op.alAgotar && op.alAgotar(registro.slice()); } catch (e) {}
        return Promise.resolve(null);
      }
      var f = fuentes[i];
      if (descartadas[f.id]) return buscarDesde(i + 1);
      var t0 = Date.now();
      return Promise.resolve()
        .then(function () { return probar(f, ms); })
        .catch(function () { return { ok: false, motivo: 'error' }; })
        .then(function (r) {
          anotar(f, r || { ok: false, motivo: 'error' }, t0);
          if (r && r.ok) { idx = i; enUso = f; return f; }
          descartadas[f.id] = 1;
          return buscarDesde(i + 1);
        });
    }

    return {
      fuentes: function () { return fuentes.slice(); },
      elegir: function () { return buscarDesde(0); },
      siguiente: function (motivo) {
        if (enUso) {
          descartadas[enUso.id] = 1;
          registro.push({ id: enUso.id, label: enUso.label, url: enUso.url, ok: false, motivo: motivo || 'reproductor', ms: 0, at: Date.now() });
        }
        return buscarDesde(idx + 1);
      },
      actual: function () { return enUso; },
      historial: function () { return registro.slice(); },
      reiniciar: function () { idx = -1; enUso = null; registro = []; descartadas = {}; }
    };
  }

  /* ---------------------------------------------------------------------------
     4. CONEXIÓN CON LA CAPA NATIVA
     ------------------------------------------------------------------------- */

  function hayNativo() {
    try { return !!(window.AndroidApp && typeof window.AndroidApp.playNative === 'function'); } catch (e) { return false; }
  }

  /**
   * CONECTAR (B): qué hace la pantalla con cada tipo de fuente.
   * `item` es el ítem original; `fuente` la elegida. Cada adaptador recibe una COPIA
   * del ítem con la URL de esa fuente, así tu código de siempre no se entera.
   *
   * - stream → tu abrirNativo(item) (arma el JSON y llama AndroidApp.playNative).
   * - page   → con la app nueva, abrirNativo con item.pg = 1 (el reproductor nativo
   *            usa el Detector para encontrar el video); sin app nativa, abrirEmbed.
   *
   * abrirNativo y abrirEmbed están dentro del script principal (no son globales):
   * exponelas una vez al final de ese script, por ejemplo:
   *     window.jkAbrirNativo = abrirNativo; window.jkAbrirEmbed = abrirEmbed;
   */
  var ADAPTADORES = {
    stream: function (copia) {
      if (hayNativo() && typeof window.jkAbrirNativo === 'function') { window.jkAbrirNativo(copia); return true; }
      return false;   /* sin app nativa: que tu play() siga con el reproductor web */
    },
    page: function (copia) {
      if (hayNativo() && typeof window.jkAbrirNativo === 'function') { copia.pg = 1; window.jkAbrirNativo(copia); return true; }
      if (typeof window.jkAbrirEmbed === 'function') { copia.em = true; window.jkAbrirEmbed(copia); return true; }
      return false;
    }
  };

  /** Copia superficial del ítem con la URL y el tipo de la fuente elegida. */
  function itemConFuente(item, f) {
    var c = {};
    for (var k in item) if (Object.prototype.hasOwnProperty.call(item, k)) c[k] = item[k];
    c.u = f.url;
    c.grp = undefined; c.srv = undefined;       /* ya elegimos: que no vuelva a preguntar */
    c.pg = f.kind === 'page' ? 1 : 0;
    c.em = false;
    if (f.headers && Object.keys(f.headers).length) c.cabeceras = f.headers;
    c.__fuente = f.id;
    return c;
  }

  /* Reproducción en curso, para poder reintentar cuando el nativo avisa un error. */
  var enCurso = null;   /* { item, gestor, opciones } */

  /**
   * reproducir(item, opciones) — el punto de entrada.
   *   opciones.timeoutMs, opciones.probar : van al gestor.
   *   opciones.avisar(texto)              : para mostrar estados (p. ej. tu toast()).
   *   opciones.alAgotar(historial)        : ninguna fuente anduvo.
   * Devuelve Promise<boolean>: true si se mandó al reproductor.
   */
  function reproducir(item, opciones) {
    opciones = opciones || {};
    var avisar = typeof opciones.avisar === 'function' ? opciones.avisar : function () {};
    var gestor = crearGestor({
      fuentes: desdeItem(item),
      timeoutMs: opciones.timeoutMs,
      probar: opciones.probar,
      alIntentar: function (f, r) { if (!r.ok) avisar(f.label + ': ' + (r.motivo === 'tiempo' ? 'no respondió a tiempo' : 'no anda') + '. Probando otra…'); },
      alAgotar: function (h) { avisar('Ninguna señal respondió.'); try { opciones.alAgotar && opciones.alAgotar(h); } catch (e) {} }
    });
    enCurso = { item: item, gestor: gestor, opciones: opciones };
    return gestor.elegir().then(function (f) { return f ? despachar(item, f) : false; });
  }

  function despachar(item, f) {
    var a = ADAPTADORES[f.kind] || ADAPTADORES.stream;
    try { return !!a(itemConFuente(item, f)); } catch (e) { return false; }
  }

  /**
   * CONECTAR (C): el reproductor nativo tiene que llamar a esta función cuando una
   * fuente no se puede reproducir:  window.jkFuenteFallo(url, motivo)
   * Hoy PlayerActivity, ante un error, prueba solo la señal siguiente del canal y, si
   * no queda ninguna, muestra «No se pudo reproducir este enlace». Para que el reintento
   * lo maneje ESTE módulo, la APK tiene que avisar a la pantalla (una línea en Kotlin):
   *     web.evaluateJavascript("window.jkFuenteFallo&&jkFuenteFallo(" + JSONObject.quote(url) + ",'reproductor')", null)
   * Mientras la APK no lo haga, el fallback del reproductor sigue siendo el nativo.
   */
  window.jkFuenteFallo = function (url, motivo) {
    if (!enCurso) return;
    var actual = enCurso.gestor.actual();
    if (!actual || (url && actual.url !== url)) return;     /* aviso viejo: se ignora */
    var avisar = enCurso.opciones.avisar || function () {};
    avisar(actual.label + ' falló. Probando la siguiente…');
    enCurso.gestor.siguiente(motivo || 'reproductor').then(function (f) {
      if (f) despachar(enCurso.item, f);
    });
  };

  window.JKFuentes = {
    normalizar: normalizar,
    normalizarLista: normalizarLista,
    desdeItem: desdeItem,
    probarPorDefecto: probarPorDefecto,
    crearGestor: crearGestor,
    reproducir: reproducir,
    adaptadores: ADAPTADORES,      /* se pueden reemplazar: JKFuentes.adaptadores.stream = fn */
    enCurso: function () { return enCurso; }
  };
})();

/* ============================================================================
   CÓMO ENCHUFARLO (resumen)
   1. Al final del script principal (dentro de su función, donde viven play() y
      abrirNativo()), agregá:
          window.jkAbrirNativo = abrirNativo;
          window.jkAbrirEmbed = abrirEmbed;
   2. Pegá este archivo en un <script> nuevo antes de </body>.
   3. En play(item), donde hoy decide el reproductor, por ejemplo antes de
      `if (decidirReproductor(item)) return;`:
          if (window.JKFuentes && item && item.type === 'live' && item.grp && item.grp.length > 1) {
            JKFuentes.reproducir(item, { avisar: toast });
            return;
          }
      (Empezá solo con canales agrupados; películas y series siguen como están.)
   4. Opcional, APK: que PlayerActivity llame a window.jkFuenteFallo(url) al fallar
      (ver CONECTAR C). Sin eso, todo anda igual: el módulo elige la primera señal
      que responde y el reproductor nativo sigue con su propio cambio de señal.
   ========================================================================== */
