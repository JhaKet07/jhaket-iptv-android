/* ============================================================================
   JhaKet · Fuentes propias por la app Android (conecta con JKFuentes)
   ----------------------------------------------------------------------------
   Pide a la app Android (AndroidApp.buscarFuentes) las fuentes de un ítem PROPIO
   y espera la respuesta en window.jkRecibirFuentes, por requestId, con tiempo límite.
   Después usa JKFuentes (jk-fuentes.js) para elegir y despachar.

   Va en su propio <script>, DESPUÉS del de jk-fuentes.js.
   ========================================================================== */
(function () {
  'use strict';

  var pendientes = {};      /* requestId → { resolver, reloj } */
  var n = 0;

  /* Receptor global: lo llama la app Android con el resultado. */
  window.jkRecibirFuentes = function (r) {
    try {
      if (typeof r === 'string') r = JSON.parse(r);
      var p = r && pendientes[r.requestId];
      if (!p) return;                            /* respuesta vieja o ajena: se ignora */
      clearTimeout(p.reloj);
      delete pendientes[r.requestId];
      p.resolver({ ok: !!r.ok, candidatos: Array.isArray(r.candidatos) ? r.candidatos : [], error: r.error || '' });
    } catch (e) {}
  };

  function hayResolutor() {
    try { return !!(window.AndroidApp && typeof window.AndroidApp.buscarFuentes === 'function'); } catch (e) { return false; }
  }

  /**
   * pedirFuentes({ itemId, sourceKey, type }, ms) → Promise<{ok, candidatos, error}>
   * Nunca falla: si no hay app, se pasa del tiempo o algo sale mal, devuelve ok:false.
   */
  function pedirFuentes(ref, ms) {
    ms = +ms > 0 ? +ms : 12000;
    if (!hayResolutor()) return Promise.resolve({ ok: false, candidatos: [], error: 'sin-app' });
    var requestId = 'jkf' + Date.now().toString(36) + (++n);
    return new Promise(function (resolver) {
      var reloj = setTimeout(function () {
        delete pendientes[requestId];
        resolver({ ok: false, candidatos: [], error: 'tiempo' });
      }, ms);
      pendientes[requestId] = { resolver: resolver, reloj: reloj };
      try {
        window.AndroidApp.buscarFuentes(JSON.stringify({
          requestId: requestId,
          itemId: String(ref.itemId || ''),
          sourceKey: String(ref.sourceKey || ''),
          type: ref.type || 'movie'
        }));
      } catch (e) {
        clearTimeout(reloj); delete pendientes[requestId];
        resolver({ ok: false, candidatos: [], error: 'puente' });
      }
    });
  }

  /**
   * reproducirPropio(item, ref, opciones) → Promise<boolean>
   *   item : el ítem de la pantalla (para nombre, logo, tipo).
   *   ref  : { itemId, sourceKey, type } — el identificador propio.
   * Pide las fuentes a la app y se las pasa a JKFuentes para elegir y despachar.
   */
  function reproducirPropio(item, ref, opciones) {
    opciones = opciones || {};
    var avisar = typeof opciones.avisar === 'function' ? opciones.avisar : function () {};
    if (!window.JKFuentes) return Promise.resolve(false);
    return pedirFuentes(ref, opciones.esperaMs).then(function (r) {
      if (!r.candidatos.length) {
        avisar(r.error === 'tiempo' ? 'La fuente tardó demasiado. Probá de nuevo.' : 'Este contenido no tiene fuente disponible.');
        return false;
      }
      /* Se arma un ítem con esas fuentes como "señales" y JKFuentes hace el resto
         (elige la primera que responde y la manda al reproductor). */
      var copia = {};
      for (var k in item) if (Object.prototype.hasOwnProperty.call(item, k)) copia[k] = item[k];
      copia.u = r.candidatos[0].url;
      copia.srv = undefined;
      copia.grp = r.candidatos.map(function (c, i) {
        return { u: c.url, n: c.label || ('Fuente ' + (i + 1)), pg: c.kind === 'page' };
      });
      return window.JKFuentes.reproducir(copia, opciones);
    });
  }

  window.JKFuentesPropias = { pedirFuentes: pedirFuentes, reproducirPropio: reproducirPropio, hayResolutor: hayResolutor };
})();

/* ============================================================================
   CÓMO CONECTARLO
   1. De dónde sale el identificador: en la lista, cada contenido propio lleva una marca,
      por ejemplo jk-src="bunny:abcd-1234". Al leer la lista (función que arma `cur`,
      cerca de la línea 2509) se agrega:   src: attrs['jk-src'] || ''
      y en rebuild() (línea ~2958):        if (r.src) it.src = r.src;
   2. En play(item), antes del bloque de JKFuentes:
        if (item && item.src && window.JKFuentesPropias && JKFuentesPropias.hayResolutor()) {
          JKFuentesPropias.reproducirPropio(item, { sourceKey: item.src, type: item.type }, { avisar: toast })
            .then(function (ok) { if (!ok) toast('No se pudo abrir este contenido.'); });
          return;
        }
   3. Servidor: falta la acción "fuente.resolver" en endpoints/ext/action_POST.ts, que recibe
      { itemId, sourceKey, type }, busca ESE identificador en tu biblioteca (por ejemplo, el id
      del video en Bunny) y devuelve { candidatos: [{ url, label, kind, priority }] } con el
      enlace firmado. Sin esa acción, el resolutor contesta "Este contenido no tiene fuente".
   ========================================================================== */
