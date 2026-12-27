/* ===== Mi lista (este dispositivo) — PRUEBA, solo administrador =====
   Una lista M3U o una cuenta Xtream que queda guardada en ESTE teléfono o tele. Se baja
   directo desde el dispositivo (sin pasar por el servidor de JhaKet) y se muestra junto
   al resto. No se reparte a nadie. Mientras sea prueba, solo la ve el administrador. */
const MIA_CLAVE = 'jk:mis-listas';
const MIA_PRUEBA = true;   /* al liberarla para todos: false */
function miaHabilitada() { try { return !MIA_PRUEBA || isAdmin(); } catch (e) { return false; } }
function miaConfig() { try { const a = JSON.parse(localStorage.getItem(MIA_CLAVE) || '[]'); return Array.isArray(a) ? a : []; } catch (e) { return []; } }
function miaGuardarConfig(a) { try { localStorage.setItem(MIA_CLAVE, JSON.stringify(a)); } catch (e) {} }
function miaUrl(c) {
  if (c.tipo === 'xtream') {
    let s = String(c.servidor || '').trim().replace(/\/+$/, '');
    if (!/^https?:\/\//i.test(s)) s = 'http://' + s;
    return s + '/get.php?username=' + encodeURIComponent(c.usuario || '') + '&password=' + encodeURIComponent(c.clave || '') + '&type=m3u_plus&output=ts';
  }
  return String(c.url || '').trim();
}
async function miaBajar(url) {
  if (window.AndroidApp && typeof AndroidApp.descargarLista === 'function') {
    await new Promise(r => setTimeout(r, 30));   /* deja pintar el aviso antes de bajar */
    const t = String(AndroidApp.descargarLista(url) || '');
    if (t.startsWith('ERR:')) throw new Error('No se pudo bajar la lista: ' + t.slice(4) + '.');
    return t;
  }
  if (window.AndroidApp) throw new Error('Para "Mi lista" hace falta la app actualizada (v54 o más nueva).');
  return fetchText(url);
}
/* Lo bajado se guarda en el dispositivo (IndexedDB) para abrir al instante la próxima vez. */
async function miaItems(c) { try { const g = await kvGet('mia:' + c.id); return g && Array.isArray(g.items) ? g : null; } catch (e) { return null; } }
async function miaActualizar(c) {
  const texto = await miaBajar(miaUrl(c));
  const items = parseM3U(texto);
  if (!items.length) throw new Error('La lista se bajó pero no trae ningún canal, película ni serie.');
  const v = 'mia' + Date.now().toString(36);
  await kvSet('mia:' + c.id, { v, items, at: Date.now() });
  return { v, items };
}
async function miaListas() {
  if (!miaHabilitada()) return [];
  const out = [];
  for (const c of miaConfig()) {
    const g = await miaItems(c);
    if (g) out.push({ id: 'mia-' + c.id, name: (c.nombre || 'Mi lista') + ' (este dispositivo)', source: 'dispositivo', updated: g.at || Date.now(), v: g.v, items: g.items, mia: true });
  }
  return out;
}
/* Se suman a las listas del servidor sin tocar cómo se bajan esas. */
try {
  const _dbAllMia = dbAll;
  dbAll = async function (previas) {
    const srv = await _dbAllMia((previas || []).filter(L => !L.mia));
    return srv.filter(L => !L.mia).concat(await miaListas());
  };
  const _guardadasMia = listasGuardadas;
  listasGuardadas = async function () {
    const g = await _guardadasMia();
    if (!g) return g;
    return g.concat(await miaListas());
  };
} catch (e) {}
async function miaRefrescarPantalla() {
  try {
    const propias = await miaListas();
    S.lists = S.lists.filter(L => !L.mia).concat(propias);
    rebuild(); updateCounts(); refreshGroups(); renderList(true);
  } catch (e) {}
}
/* Al abrir: si alguna lista propia tiene más de 12 h, se vuelve a bajar en silencio. */
setTimeout(async () => {
  if (!miaHabilitada()) return;
  let cambio = false;
  for (const c of miaConfig()) {
    const g = await miaItems(c);
    if (g && Date.now() - (g.at || 0) < 12 * 3600e3) continue;
    try { await miaActualizar(c); cambio = true; } catch (e) {}
  }
  if (cambio) miaRefrescarPantalla();
}, 8000);

function abrirMiLista() {
  if (!miaHabilitada()) { toast('Disponible pronto.'); return; }
  const d = el('dialog', { class: 'ask ped agr arm' });
  const cerrar = () => { try { d.close(); } catch {} d.remove(); };
  let tipo = 'm3u';
  const campo = (etiqueta, control, id) => { control.id = id; return el('div', { class: 'field' }, el('label', { for: id, text: etiqueta }), control); };
  const nombre = el('input', { type: 'text', maxlength: '40', placeholder: 'Mi lista', autocomplete: 'off' });
  const url = el('input', { type: 'url', inputmode: 'url', placeholder: 'http://…/lista.m3u', autocomplete: 'off', spellcheck: 'false' });
  const servidor = el('input', { type: 'url', inputmode: 'url', placeholder: 'http://servidor:puerto', autocomplete: 'off', spellcheck: 'false' });
  const usuario = el('input', { type: 'text', autocomplete: 'off', spellcheck: 'false', autocapitalize: 'off' });
  const clave = el('input', { type: 'password', autocomplete: 'off' });
  const fM3u = el('div', {}, campo('Dirección de la lista M3U', url, 'miaUrl'));
  const fXt = el('div', {}, campo('Servidor', servidor, 'miaSrv'), campo('Usuario', usuario, 'miaUsr'), campo('Contraseña', clave, 'miaPwd'));
  const chips = el('div', { class: 'ped-tipos', role: 'group', 'aria-label': 'Tipo' });
  const bM = el('button', { class: 'ped-tipo on', type: 'button', text: 'Lista M3U' });
  const bX = el('button', { class: 'ped-tipo', type: 'button', text: 'Cuenta Xtream' });
  const aplicar = () => { bM.classList.toggle('on', tipo === 'm3u'); bX.classList.toggle('on', tipo === 'xtream'); fM3u.hidden = tipo !== 'm3u'; fXt.hidden = tipo !== 'xtream'; };
  bM.addEventListener('click', () => { tipo = 'm3u'; aplicar(); });
  bX.addEventListener('click', () => { tipo = 'xtream'; aplicar(); });
  chips.append(bM, bX);
  const estado = el('p', { class: 'ask-t', 'aria-live': 'polite' });
  const lista = el('div', { class: 'ped-list agr-list' });
  const pintar = async () => {
    lista.textContent = '';
    const cfg = miaConfig();
    if (!cfg.length) { lista.append(el('p', { class: 'ask-t', text: 'Todavía no cargaste ninguna.' })); return; }
    for (const c of cfg) {
      const g = await miaItems(c);
      const info = g ? g.items.length + ' entradas · ' + new Date(g.at).toLocaleString('es-AR', { dateStyle: 'short', timeStyle: 'short' }) : 'sin bajar';
      lista.append(el('div', { class: 'ped-item arm-it' },
        el('span', { class: 'arm-chip ' + (c.tipo === 'xtream' ? 'ifr' : 'dir'), text: c.tipo === 'xtream' ? 'XTREAM' : 'M3U' }),
        el('div', { class: 'arm-txt' }, el('b', { text: c.nombre || 'Mi lista' }), el('small', { text: info })),
        el('div', { style: 'display:flex;gap:6px' },
          el('button', { class: 'btn', type: 'button', text: '↻', 'aria-label': 'Actualizar', onclick: () => cargar(c) }),
          el('button', { class: 'btn', type: 'button', text: '✕', 'aria-label': 'Quitar', onclick: async () => {
            miaGuardarConfig(miaConfig().filter(x => x.id !== c.id));
            try { await kvSet('mia:' + c.id, null); } catch (e) {}
            await miaRefrescarPantalla(); pintar(); toast('Lista quitada de este dispositivo');
          } }))));
    }
  };
  const cargar = async c => {
    estado.textContent = 'Bajando «' + (c.nombre || 'Mi lista') + '» desde este dispositivo… puede tardar si es grande.';
    try {
      const r = await miaActualizar(c);
      estado.textContent = 'Listo: ' + r.items.length + ' entradas.';
      await miaRefrescarPantalla(); pintar();
    } catch (e) { estado.textContent = e.message || 'No se pudo bajar la lista.'; }
  };
  const guardar = el('button', { class: 'btn primary', type: 'button', text: 'Guardar y cargar', onclick: async () => {
    const c = { id: Date.now().toString(36), tipo, nombre: nombre.value.trim() || 'Mi lista' };
    if (tipo === 'm3u') {
      c.url = url.value.trim();
      if (!/^https?:\/\//i.test(c.url)) { estado.textContent = 'La dirección tiene que empezar con http:// o https://'; return; }
    } else {
      c.servidor = servidor.value.trim(); c.usuario = usuario.value.trim(); c.clave = clave.value;
      if (!c.servidor || !c.usuario || !c.clave) { estado.textContent = 'Completá servidor, usuario y contraseña.'; return; }
    }
    miaGuardarConfig(miaConfig().concat([c]));
    url.value = ''; clave.value = '';
    await cargar(c);
  } });
  d.append(el('div', { class: 'dlg-body' },
    el('button', { class: 'ped-cerrar', type: 'button', 'aria-label': 'Cerrar', title: 'Cerrar', onclick: cerrar }),
    el('h2', { text: 'Mi lista (este dispositivo)' }),
    el('p', { class: 'ask-t', text: 'Una lista M3U o una cuenta Xtream tuya. Se guarda solo en este dispositivo, se baja desde acá y no se manda al servidor ni la ven otros usuarios. Versión de prueba: solo la ve el administrador.' }),
    chips, campo('Nombre', nombre, 'miaNom'), fM3u, fXt, estado,
    el('div', { class: 'ask-acts' }, guardar),
    el('h3', { class: 'rev-h', text: 'Guardadas en este dispositivo' }), lista));
  d.addEventListener('cancel', e => { e.preventDefault(); cerrar(); });
  document.body.append(d);
  aplicar(); pintar();
  d.showModal();
}

