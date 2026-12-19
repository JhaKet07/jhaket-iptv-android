/* ===== Armador de listas M3U (administrador) =====
   Se busca en el catálogo (TMDB, el mismo de Agregar contenido), se pega el link o el
   código iframe y la entrada va a un borrador guardado en el teléfono. Nada va al servidor
   hasta que el administrador sube el archivo él mismo. Al final: Descargar .m3u o Copiar. */
function abrirArmador() {
  const CLAVE = 'jk:armador-m3u';
  let items = [];
  try { items = JSON.parse(localStorage.getItem(CLAVE) || '[]') || []; } catch (e) { items = []; }
  const guardarBorrador = () => { try { localStorage.setItem(CLAVE, JSON.stringify(items)); } catch (e) {} };
  const d = el('dialog', { class: 'ask ped agr arm' });
  const cerrar = () => { try { d.close(); } catch {} d.remove(); };
  let tipo = 'movie', elegido = null, serieSel = null, pedido = 0, tBusca = 0;
  const campo = (etiqueta, control, id) => { control.id = id; return el('div', { class: 'field' }, el('label', { for: id, text: etiqueta }), control); };
  const attr = s => String(s == null ? '' : s).replace(/"/g, "'").replace(/[\r\n]+/g, ' ').trim();

  /* ¿Qué es lo pegado? directo / iframe / web / error */
  function detectar(raw) {
    const t = String(raw || '').trim();
    if (!t) return null;
    if (/<iframe/i.test(t)) {
      const m = t.match(/src\s*=\s*["']([^"']+)["']/i) || t.match(/src\s*=\s*([^\s>]+)/i);
      if (!m) return { k: 'x', txt: 'Es un código iframe pero no tiene src.' };
      const src = m[1].replace(/&amp;/g, '&');
      if (!/^https?:\/\//i.test(src)) return { k: 'x', txt: 'El src del iframe tiene que empezar con http:// o https://.' };
      return { k: 'i', src, linea: '<iframe src="' + src.replace(/"/g, '%22') + '" allowfullscreen></iframe>' };
    }
    let u = t.split(/\s+/)[0];
    if (!/^https?:\/\//i.test(u) && /^[a-z0-9-]+(\.[a-z0-9-]+)+/i.test(u)) u = 'https://' + u;
    if (!/^https?:\/\//i.test(u)) return { k: 'x', txt: 'Tiene que empezar con http://, https:// o ser un código <iframe>.' };
    const fmt = (u.split(/[?#]/)[0].toLowerCase().match(/\.(m3u8|mpd|mp4|mkv|webm|ts|mov|avi|m4v|mp3|aac)$/) || [])[1];
    return fmt ? { k: 'd', src: u, linea: u, fmt } : { k: 'w', src: u, linea: u };
  }
  function pintarDeteccion(box, valor) {
    const r = detectar(valor);
    box.className = 'arm-det';
    if (!r) { box.textContent = ''; box.hidden = true; return r; }
    box.hidden = false;
    if (r.k === 'x') { box.classList.add('mal'); box.textContent = 'No sirve así: ' + r.txt; }
    else if (r.k === 'i') { box.classList.add('ifr'); box.textContent = 'Código iframe → se abre con el reproductor de la página.'; }
    else if (r.k === 'd') { box.classList.add('dir'); box.textContent = 'Enlace directo (' + r.fmt.toUpperCase() + ') → se abre en el reproductor de JhaKet.'; }
    else box.textContent = 'Enlace sin formato conocido → JhaKet lo prueba en su reproductor. Si es una página, pegá su código iframe.';
    return r;
  }

  /* ---- Tipo ---- */
  const chips = el('div', { class: 'ped-tipos', role: 'group', 'aria-label': 'Qué vas a sumar' });
  const botones = [['movie', 'Película'], ['series', 'Serie'], ['live', 'Canal de TV']].map(([k, t]) => {
    const b = el('button', { class: 'ped-tipo', type: 'button', text: t, 'data-k': k });
    b.addEventListener('click', () => { tipo = k; aplicarTipo(); });
    return b;
  });
  chips.append(...botones);

  /* ---- Catálogo ---- */
  const q = el('input', { type: 'search', autocomplete: 'off', spellcheck: 'false' });
  const res = el('div', { class: 'cat-res' });
  const elegida = el('div', { class: 'cat-elegida', hidden: '' });
  const fCat = el('div', { class: 'cat-box' }, campo('Catálogo', q, 'armQ'), res, elegida);

  /* ---- Película / canal ---- */
  const nombre = el('input', { type: 'text', maxlength: '120', autocomplete: 'off' });
  const anio = el('input', { type: 'text', inputmode: 'numeric', maxlength: '4', placeholder: '2026', autocomplete: 'off' });
  const grupo = el('input', { type: 'text', maxlength: '80', autocomplete: 'off' });
  const logo = el('input', { type: 'url', inputmode: 'url', placeholder: 'https://… (opcional)', autocomplete: 'off' });
  const link = el('textarea', { rows: '2', inputmode: 'url', placeholder: 'Pegá el link o el código <iframe>', autocomplete: 'off', spellcheck: 'false' });
  const detLink = el('p', { class: 'arm-det', hidden: '' });
  link.addEventListener('input', () => pintarDeteccion(detLink, link.value));
  const fAnio = campo('Año', anio, 'armAnio');
  const fNombre = campo('Nombre', nombre, 'armNombre');
  const fLogo = campo('Póster', logo, 'armLogo');
  const btnSumar = el('button', { class: 'btn primary', type: 'button', text: '＋ Sumar al borrador' });
  const bloqueSimple = el('div', { class: 'arm-simple' },
    campo('Link o código iframe', link, 'armLink'), detLink, fNombre,
    el('div', { class: 'agr-te' }, fAnio, campo('Grupo (opcional)', grupo, 'armGrupo')),
    fLogo, el('div', { class: 'ask-acts' }, btnSumar));

  /* ---- Serie: temporadas y episodios ---- */
  const eps = el('div', { class: 'cat-eps', hidden: '' });

  function aplicarTipo() {
    botones.forEach(b => b.classList.toggle('on', b.dataset.k === tipo));
    fCat.hidden = tipo === 'live';
    q.placeholder = tipo === 'series' ? 'Buscar una serie (ej.: El Eternauta)' : 'Buscar una película (ej.: Duna)';
    bloqueSimple.hidden = tipo === 'series';
    eps.hidden = tipo !== 'series' || !serieSel;
    fAnio.hidden = tipo === 'live';
    fNombre.querySelector('label').textContent = tipo === 'live' ? 'Nombre del canal' : 'Nombre de la película';
    fLogo.querySelector('label').textContent = tipo === 'live' ? 'Logo del canal (URL de imagen)' : 'Póster (se completa con el catálogo)';
    grupo.placeholder = tipo === 'live' ? 'Canales' : 'Películas';
    res.textContent = ''; res.hidden = false; elegida.hidden = true; elegido = null; serieSel = null; eps.textContent = '';
    if (tipo !== 'live' && q.value.trim().length >= 2) buscar();
  }

  async function buscar() {
    const yo = ++pedido, txt = q.value.trim();
    if (txt.length < 2) { res.textContent = ''; return; }
    res.hidden = false; res.textContent = ''; res.append(el('p', { class: 'cat-msj', text: 'Buscando…' }));
    try {
      const r = await API.action({ action: 'catalog.search', q: txt, kind: tipo === 'series' ? 'series' : 'movie' });
      if (yo !== pedido) return;
      res.textContent = '';
      const lista = (r && r.items) || [];
      if (!lista.length) { res.append(el('p', { class: 'cat-msj', text: 'No encontré nada con ese nombre.' })); return; }
      lista.forEach(it => res.append(el('button', { class: 'cat-it', type: 'button', title: it.overview || it.title, onclick: () => elegir(it) },
        it.poster ? el('img', { src: it.poster, alt: '', loading: 'lazy' }) : el('span', { class: 'cat-sinposter', text: it.title.slice(0, 1) }),
        el('b', { text: it.title }), el('small', { text: it.year || '' }))));
    } catch (e) { if (yo === pedido) { res.textContent = ''; res.append(el('p', { class: 'cat-msj mal', text: e.message || 'No se pudo buscar.' })); } }
  }
  q.addEventListener('input', () => { clearTimeout(tBusca); tBusca = setTimeout(buscar, 450); });

  function mostrarElegida(it, extra) {
    elegida.textContent = '';
    elegida.append(it.poster ? el('img', { src: it.poster, alt: '' }) : el('span', { class: 'cat-sinposter', text: it.title.slice(0, 1) }),
      el('div', {}, el('b', { text: it.title + (it.year ? ' (' + it.year + ')' : '') }), el('small', { text: extra })),
      el('button', { class: 'btn cat-otra', type: 'button', text: 'Cambiar', onclick: () => { elegida.hidden = true; eps.hidden = true; serieSel = null; elegido = null; res.hidden = false; q.focus(); } }));
    elegida.hidden = false; res.hidden = true;
  }
  function elegir(it) {
    if (tipo === 'series') return elegirSerie(it);
    elegido = it;
    nombre.value = it.title; anio.value = it.year || ''; if (it.poster) logo.value = it.poster;
    mostrarElegida(it, 'Ahora pegá el link y tocá «Sumar al borrador».');
    link.focus();
  }
  async function elegirSerie(it, temporada) {
    serieSel = it;
    mostrarElegida(it, 'Pegá el link de cada episodio y tocá «Sumar episodios».');
    eps.hidden = false; eps.textContent = ''; eps.append(el('p', { class: 'cat-msj', text: 'Cargando temporadas…' }));
    try {
      const r = await API.action({ action: 'catalog.series', id: it.id, season: temporada || 0 });
      if (serieSel !== it) return;
      eps.textContent = '';
      const sel = el('select', { 'aria-label': 'Temporada' });
      (r.seasons || []).forEach(s => sel.append(el('option', { value: String(s.n), text: (s.name || 'Temporada ' + s.n) + ' · ' + s.count + ' episodios' })));
      sel.value = String(r.season);
      sel.addEventListener('change', () => elegirSerie(it, +sel.value));
      eps.append(sel);
      const ya = new Set(items.filter(x => x.k === 'series' && x.tmdb === it.id && x.s === r.season).map(x => x.e));
      const filas = (r.episodes || []).map(e => {
        const inp = el('input', { type: 'text', inputmode: 'url', placeholder: 'Link o iframe del episodio ' + e.n, autocomplete: 'off', spellcheck: 'false' });
        const det = el('small', { class: 'arm-det', hidden: '' });
        inp.addEventListener('input', () => pintarDeteccion(det, inp.value));
        const fila = el('div', { class: 'cat-ep' + (ya.has(e.n) ? ' hecho' : '') }, el('span', { class: 'cat-epn', text: 'E' + e.n }),
          el('div', { class: 'cat-ept' }, el('b', { text: (e.name || 'Episodio ' + e.n) + (ya.has(e.n) ? ' · ya en el borrador' : '') }), inp, det));
        return { e, inp, fila };
      });
      filas.forEach(f => eps.append(f.fila));
      const btn = el('button', { class: 'btn primary cat-agregar', type: 'button', text: 'Sumar episodios al borrador' });
      btn.addEventListener('click', () => {
        const con = filas.filter(f => f.inp.value.trim());
        if (!con.length) { toast('Pegá el link de al menos un episodio.'); return; }
        let ok = 0, mal = 0;
        con.forEach(f => {
          const dt = detectar(f.inp.value);
          if (!dt || dt.k === 'x') { mal++; f.fila.classList.add('error'); return; }
          const i = items.findIndex(x => x.k === 'series' && x.tmdb === it.id && x.s === r.season && x.e === f.e.n);
          const nuevo = { k: 'series', show: it.title, y: it.year || '', s: r.season, e: f.e.n, n: f.e.name || '', logo: it.poster || '', g: '', tmdb: it.id, t: dt.k, line: dt.linea };
          if (i >= 0) items[i] = nuevo; else items.push(nuevo);
          ok++; f.inp.value = ''; pintarDeteccion(f.fila.querySelector('.arm-det'), ''); f.fila.classList.remove('error'); f.fila.classList.add('hecho');
        });
        guardarBorrador(); pintarBorrador();
        toast(ok + ' episodios en el borrador' + (mal ? ' · ' + mal + ' con link inválido' : ''));
      });
      eps.append(btn);
    } catch (e) { eps.textContent = ''; eps.append(el('p', { class: 'cat-msj mal', text: e.message || 'No se pudo cargar la serie.' })); }
  }

  btnSumar.addEventListener('click', () => {
    const dt = detectar(link.value);
    if (!dt || dt.k === 'x') { toast('Pegá un link válido o un código iframe.'); link.focus(); return; }
    const n = nombre.value.trim();
    if (!n) { toast('Poné el nombre.'); nombre.focus(); return; }
    const y = anio.value.trim();
    if (tipo === 'movie' && y && !/^(19|20)\d{2}$/.test(y)) { toast('El año tiene que tener 4 números.'); anio.focus(); return; }
    items.push({ k: tipo, n, y: tipo === 'live' ? '' : y, logo: logo.value.trim(), g: grupo.value.trim(), tmdb: elegido ? elegido.id : 0, t: dt.k, line: dt.linea });
    guardarBorrador(); pintarBorrador();
    toast('Sumado: ' + n);
    link.value = ''; pintarDeteccion(detLink, '');
    if (tipo === 'movie') { nombre.value = ''; anio.value = ''; logo.value = ''; elegido = null; elegida.hidden = true; res.hidden = false; q.select(); q.focus(); }
    else { nombre.value = ''; logo.value = ''; nombre.focus(); }
  });

  /* ---- Borrador ---- */
  const nombreVisible = x => {
    if (x.k === 'series') return x.show + (x.y ? ' (' + x.y + ')' : '') + ' S' + String(x.s || 1).padStart(2, '0') + 'E' + String(x.e || 1).padStart(2, '0');
    if (x.k === 'movie' && x.y) return x.n + ' (' + x.y + ')';
    return x.n;
  };
  const grupoDe = x => x.g || (x.k === 'series' ? x.show : x.k === 'live' ? 'Canales' : 'Películas');
  function aM3U() {
    const l = ['#EXTM3U'];
    items.forEach(x => {
      const n = nombreVisible(x), tp = x.k === 'live' ? 'live' : x.k === 'series' ? 'series' : 'movie';
      l.push('#EXTINF:-1 tvg-name="' + attr(n) + '"' + (x.logo ? ' tvg-logo="' + attr(x.logo) + '"' : '') + ' tvg-type="' + tp + '" group-title="' + attr(grupoDe(x)) + '",' + n.replace(/[\r\n]+/g, ' '));
      l.push(x.line);
    });
    return l.join('\n') + '\n';
  }
  const cuenta = el('p', { class: 'ask-t agr-res' });
  const lista = el('div', { class: 'ped-list agr-list' });
  function pintarBorrador() {
    cuenta.textContent = items.length ? items.length + (items.length === 1 ? ' entrada en el borrador (guardado en este teléfono)' : ' entradas en el borrador (guardado en este teléfono)') : 'El borrador está vacío.';
    lista.textContent = '';
    const nom = { live: 'Canal', movie: 'Película', series: 'Serie' };
    items.map((x, i) => [x, i]).reverse().forEach(([x, i]) => {
      lista.append(el('div', { class: 'ped-item arm-it' },
        el('span', { class: 'arm-chip ' + (x.t === 'i' ? 'ifr' : x.t === 'd' ? 'dir' : 'web'), text: x.t === 'i' ? 'IFRAME' : x.t === 'd' ? 'DIRECTO' : 'ENLACE' }),
        el('div', { class: 'arm-txt' }, el('b', { text: nombreVisible(x) + (x.k === 'series' && x.n ? ' · ' + x.n : '') }), el('small', { text: (nom[x.k] || '') + ' · ' + grupoDe(x) })),
        el('button', { class: 'btn', type: 'button', text: '✕', 'aria-label': 'Quitar', onclick: () => { items.splice(i, 1); guardarBorrador(); pintarBorrador(); } })));
    });
  }

  const nombreArchivo = () => 'jhaket-lista-' + new Date().toLocaleDateString('sv').replace(/-/g, '') + '.m3u';
  const btnBajar = el('button', { class: 'btn primary', type: 'button', text: '⬇ Descargar .m3u', onclick: () => {
    if (!items.length) { toast('El borrador está vacío.'); return; }
    const txt = aM3U(), n = nombreArchivo();
    if (window.AndroidApp && typeof window.AndroidApp.guardarArchivo === 'function') {
      let r = 'error';
      try { r = window.AndroidApp.guardarArchivo(n, txt); } catch (e) {}
      toast(r && r !== 'error' ? 'Guardada en ' + r : 'No se pudo guardar. Probá con «Copiar».');
      return;
    }
    if (window.AndroidApp) { toast('Actualizá la app para descargar. Mientras, usá «Copiar».'); return; }
    try {
      const a = el('a', { href: URL.createObjectURL(new Blob([txt], { type: 'audio/x-mpegurl' })), download: n });
      document.body.append(a); a.click(); setTimeout(() => { URL.revokeObjectURL(a.href); a.remove(); }, 2000);
    } catch (e) { toast('No se pudo descargar. Usá «Copiar».'); }
  } });
  const btnCopiar = el('button', { class: 'btn', type: 'button', text: 'Copiar', onclick: async () => {
    if (!items.length) { toast('El borrador está vacío.'); return; }
    try { await navigator.clipboard.writeText(aM3U()); toast('Lista copiada'); }
    catch (e) { const ta = el('textarea', {}); ta.value = aM3U(); document.body.append(ta); ta.select(); try { document.execCommand('copy'); toast('Lista copiada'); } catch (e2) { toast('No se pudo copiar.'); } ta.remove(); }
  } });
  const archivo = el('input', { type: 'file', accept: '.m3u,.m3u8,.txt,audio/x-mpegurl,text/plain', hidden: '' });
  archivo.addEventListener('change', async () => {
    const f = archivo.files[0]; if (!f) return;
    const txt = await f.text(); archivo.value = '';
    let meta = null, n = 0;
    txt.split(/\r?\n/).forEach(raw => {
      const l = raw.trim();
      if (!l || /^#EXTM3U/i.test(l)) return;
      if (/^#EXTINF/i.test(l)) { meta = l; return; }
      if (l.startsWith('#')) return;
      const dt = detectar(l); if (!dt || dt.k === 'x') { meta = null; return; }
      const g = k => ((meta || '').match(new RegExp(k + '="([^"]*)"', 'i')) || [])[1] || '';
      const vis = meta ? meta.slice(meta.lastIndexOf(',') + 1).trim() : 'Sin nombre';
      const tt = g('tvg-type').toLowerCase();
      const x = { k: tt === 'live' ? 'live' : tt === 'series' ? 'series' : 'movie', n: vis, y: '', logo: g('tvg-logo'), g: g('group-title'), tmdb: 0, t: dt.k, line: dt.linea };
      const se = vis.match(/^(.*?)(?:\s*\((\d{4})\))?\s+S(\d{1,3})E(\d{1,4})$/i), pa = vis.match(/^(.*?)\s*\((\d{4})\)$/);
      if (se) Object.assign(x, { k: 'series', show: se[1], y: se[2] || '', s: +se[3], e: +se[4], n: '' });
      else if (pa && x.k !== 'live') Object.assign(x, { n: pa[1], y: pa[2] });
      if (x.g === grupoDe(Object.assign({}, x, { g: '' }))) x.g = '';
      items.push(x); n++; meta = null;
    });
    guardarBorrador(); pintarBorrador();
    toast(n ? 'Importadas ' + n + ' entradas' : 'No encontré entradas en ese archivo');
  });
  const btnImportar = el('button', { class: 'btn', type: 'button', text: 'Importar', onclick: () => archivo.click() });
  let seguro = 0;
  const btnVaciar = el('button', { class: 'btn', type: 'button', text: 'Vaciar', onclick: () => {
    if (!items.length) return;
    if (Date.now() - seguro > 3000) { seguro = Date.now(); btnVaciar.textContent = '¿Seguro? Tocá de nuevo'; setTimeout(() => { btnVaciar.textContent = 'Vaciar'; }, 3000); return; }
    items = []; guardarBorrador(); pintarBorrador(); btnVaciar.textContent = 'Vaciar'; toast('Borrador vaciado');
  } });

  d.append(el('div', { class: 'dlg-body' },
    el('button', { class: 'ped-cerrar', type: 'button', 'aria-label': 'Cerrar', title: 'Cerrar', onclick: cerrar }),
    el('h2', { text: 'Armador de listas M3U' }),
    el('p', { class: 'ask-t', text: 'Buscá en el catálogo, pegá el link o el código iframe y sumalo al borrador. Se guarda en este teléfono y no va al servidor: cuando esté lista, descargá el .m3u y subilo vos.' }),
    chips, fCat, bloqueSimple, eps,
    el('h3', { class: 'rev-h', text: 'Borrador' }), cuenta,
    el('div', { class: 'ask-acts arm-acts' }, btnBajar, btnCopiar, btnImportar, btnVaciar), archivo, lista));
  d.addEventListener('cancel', e => { e.preventDefault(); cerrar(); });
  document.body.append(d);
  aplicarTipo(); pintarBorrador();
  d.showModal();
  setTimeout(() => q.focus(), 50);
}

