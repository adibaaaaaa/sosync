import {
  api, live, toast, icon, hydrateIcons, $, $$, esc, ago, clock, dateTime, tileLayer,
  TYPE_ICON, SERVICE_ICON, STATE_LABEL, registerSW, logout, ApiError,
  enablePush, pushSupported, pushActive,
} from '/js/core.js';

/* global L */

const S = {
  me: null, meta: null,
  incidents: new Map(),
  filter: 'open',
  selected: null,
  page: 'live',
  map: null, layer: null, stationMarker: null,
  miniMap: null,
  stationMap: null, stationPin: null,
  sound: false, audio: null,
};

let fitted = false;
let alarmTimer = null;
hydrateIcons();
registerSW();

try {
  S.me = await api('/api/me');
} catch (e) {
  if (e instanceof ApiError && e.status === 401) location.replace('/login?next=/dashboard&role=authority');
  throw e;
}
if (S.me.role === 'admin') location.replace('/admin');
else if (S.me.role !== 'authority') location.replace('/app');
S.meta = await api('/api/meta');

renderStation();
if (S.me.status !== 'APPROVED') {
  showGate();
} else {
  initMap();
  await loadIncidents();
}
setupPushButton();

live('/api/stream', {
  'incident.new': (i) => upsert(i, true),
  'incident.update': (i) => upsert(i),
  'incident.location': (i) => upsert(i),
  'incident.removed': ({ id }) => { S.incidents.delete(id); if (S.selected === id) closeDrawer(); renderLive(); },
  'station.status': (st) => { if (st.status !== S.me.status) location.reload(); },
}, (on) => {
  const c = $('#conn');
  c.classList.toggle('on', on);
  c.innerHTML = `<span class="dot"></span> ${on ? 'Live — receiving alerts' : 'Reconnecting…'}`;
  if (on && S.page !== 'gate') loadIncidents(); // catch anything missed while disconnected
});

// -------------------------------------------------------------- station
function renderStation() {
  const svc = S.me.service;
  $('#stIcon').className = `st-icon s-${svc}`;
  $('#stIcon').innerHTML = icon(SERVICE_ICON[svc]);
  $('#stName').textContent = S.me.name;
  $('#stType').textContent = `${S.me.institution} · ${S.me.district || '—'}`;
}

// ------------------------------------------------------------- incidents
async function loadIncidents() {
  const list = await api('/api/authority/incidents').catch(() => null);
  if (!list) return;
  S.incidents = new Map(list.map((i) => [i.id, i]));
  renderLive();
}

function upsert(inc, isNew = false) {
  const prev = S.incidents.get(inc.id);
  S.incidents.set(inc.id, inc);
  const mine = inc.mine;
  if (isNew || (mine?.state === 'PENDING' && prev?.mine?.authorityId !== mine?.authorityId)) {
    if (mine?.state === 'PENDING') alarm(inc);
  }
  if (prev && prev.status !== 'CANCELLED' && inc.status === 'CANCELLED') toast(`Incident #${inc.id} cancelled by the citizen`, { sub: 'Stand down.' });
  renderLive();
  if (S.selected === inc.id) renderDrawer();
}

function isOpen(i) { return i.status !== 'RESOLVED' && i.status !== 'CANCELLED'; }
function myState(i) { return i.mine?.state; }

function visible() {
  const all = [...S.incidents.values()];
  const rank = { PENDING: 0, EN_ROUTE: 1, ON_SCENE: 2 };
  return all
    .filter((i) => (S.filter === 'open' ? isOpen(i) && i.mine && ['PENDING', 'EN_ROUTE', 'ON_SCENE'].includes(myState(i)) : !isOpen(i) || ['DONE', 'CANCELLED'].includes(myState(i))))
    .sort((a, b) => (rank[myState(a)] ?? 9) - (rank[myState(b)] ?? 9) || b.createdAt - a.createdAt);
}

function counts() {
  const open = [...S.incidents.values()].filter(isOpen);
  const c = { PENDING: 0, EN_ROUTE: 0, ON_SCENE: 0 };
  open.forEach((i) => { if (c[myState(i)] != null) c[myState(i)]++; });
  return c;
}

function renderLive() {
  const c = counts();
  const busy = c.EN_ROUTE + c.ON_SCENE;
  const free = Math.max(0, S.me.totalUnits - busy);
  $('#kNew').textContent = c.PENDING;
  $('#kRoute').textContent = c.EN_ROUTE;
  $('#kScene').textContent = c.ON_SCENE;
  $('#kUnits').textContent = `${free}/${S.me.totalUnits}`;
  $('#kMeter').style.width = `${(free / S.me.totalUnits) * 100}%`;
  $('#navCount').textContent = c.PENDING;
  $('#navCount').classList.toggle('hidden', !c.PENDING);
  document.title = c.PENDING ? `(${c.PENDING}) New alert — SOSync` : 'Dispatch — SOSync';

  const list = visible();
  const box = $('#incList');
  if (!list.length) {
    box.innerHTML = S.filter === 'open'
      ? `<div class="empty">${icon('check')}<b>All clear</b><span class="small">New alerts for ${esc(S.me.name)} will appear here with a siren.</span></div>`
      : `<div class="empty"><span class="small">No closed incidents in the last hour.</span></div>`;
  } else {
    box.innerHTML = list.map((i) => {
      const m = i.mine || {};
      const who = i.citizen?.name || 'Citizen';
      return `<button class="inc t-${i.type} ${m.state === 'PENDING' ? 'pending' : ''} ${S.selected === i.id ? 'sel' : ''}" data-id="${i.id}">
        <span class="ti">${icon(TYPE_ICON[i.type], 'lg')}</span>
        <b>${esc(i.typeLabel)} · ${esc(who)}</b>
        <span class="pill ${m.state}">${m.state === 'PENDING' ? '<span class="dot"></span>' : ''}${esc(m.state === 'PENDING' ? 'New' : STATE_LABEL[m.state] || '')}</span>
        <span class="meta">
          <span>${icon('clock', 'sm')} ${ago(i.createdAt)}</span>
          ${m.distanceKm != null ? `<span>${icon('pin', 'sm')} ${m.distanceKm} km${m.state === 'EN_ROUTE' && m.etaMin ? ` · ETA ${m.etaMin} min` : ''}</span>` : '<span>No GPS</span>'}
          ${i.citizen?.bloodGroup ? `<span>${icon('drop', 'sm')} ${esc(i.citizen.bloodGroup)}</span>` : ''}
          ${m.state === 'PENDING' ? `<span class="left mono" data-deadline="${m.updatedAt + (i.acceptTimeoutSec || 60) * 1000}"></span>` : ''}
        </span>
        ${flagTags(i)}
      </button>`;
    }).join('');
    $$('.inc', box).forEach((b) => b.addEventListener('click', () => openDrawer(+b.dataset.id)));
  }
  drawMap();
}

// ------------------------------------------------------------------ map
function stationIcon() {
  return L.divIcon({ className: '', html: `<div class="map-pin-station s-${S.me.service}">${icon(SERVICE_ICON[S.me.service])}</div>`, iconSize: [30, 30], iconAnchor: [15, 15] });
}

function initMap() {
  S.map = L.map('map', { zoomControl: true }).setView(S.me.lat ? [S.me.lat, S.me.lng] : [23.78, 90.4], 13);
  tileLayer(L).addTo(S.map);
  S.layer = L.layerGroup().addTo(S.map);
}

// (fitted is declared at the top)
function drawMap() {
  if (!S.map) return;
  S.layer.clearLayers();
  const pts = [];
  if (S.me.lat != null) {
    pts.push([S.me.lat, S.me.lng]);
    L.marker([S.me.lat, S.me.lng], { icon: stationIcon(), zIndexOffset: -100 }).bindTooltip(S.me.name).addTo(S.layer);
  }
  for (const i of S.incidents.values()) {
    if (!isOpen(i) || i.lat == null) continue;
    const pending = myState(i) === 'PENDING';
    const ll = [i.lat, i.lng];
    pts.push(ll);
    if (i.accuracy) L.circle(ll, { radius: i.accuracy, weight: 1, color: '#e11d2e', fillOpacity: 0.06 }).addTo(S.layer);
    L.marker(ll, { icon: L.divIcon({ className: '', html: `<div class="map-pin-incident t-${i.type} ${pending ? 'pending' : ''}">${icon(TYPE_ICON[i.type])}</div>`, iconSize: [30, 30], iconAnchor: [4, 30] }) })
      .bindTooltip(`${i.typeLabel} · ${i.citizen?.name || ''}`).on('click', () => openDrawer(i.id)).addTo(S.layer);
  }
  if (!fitted && pts.length > 1) { S.map.fitBounds(pts, { padding: [40, 40], maxZoom: 14 }); fitted = true; }
  setTimeout(() => S.map.invalidateSize(), 50);
}

// --------------------------------------------------------------- drawer
function openDrawer(id) {
  S.selected = id;
  $('#drawer').classList.add('open');
  $('#drawer').setAttribute('aria-hidden', 'false');
  renderDrawer();
  renderLive();
  const i = S.incidents.get(id);
  if (i?.lat != null) S.map.panTo([i.lat, i.lng]);
}

function closeDrawer() {
  S.selected = null;
  $('#drawer').classList.remove('open');
  $('#drawer').setAttribute('aria-hidden', 'true');
  if (S.miniMap) { S.miniMap.remove(); S.miniMap = null; }
  renderLive();
}
$('#dClose').addEventListener('click', closeDrawer);
document.addEventListener('keydown', (e) => { if (e.key === 'Escape' && S.selected) closeDrawer(); });

function renderDrawer() {
  const i = S.incidents.get(S.selected);
  if (!i) return closeDrawer();
  const m = i.mine || {};
  const c = i.citizen || {};
  $('#dId').textContent = `#${i.id} · ${dateTime(i.createdAt)}`;
  $('#dTitle').textContent = `${i.typeLabel} emergency`;
  $('#dPill').className = `pill ${m.state}`;
  $('#dPill').textContent = m.state === 'PENDING' ? 'New' : STATE_LABEL[m.state] || i.status;

  const dir = i.lat != null ? `https://www.google.com/maps/dir/?api=1&destination=${i.lat},${i.lng}&travelmode=driving` : null;
  const others = i.assignments.filter((a) => a.authorityId !== S.me.id);
  $('#dBody').innerHTML = `
    ${flagNotes(i)}
    ${i.lat != null ? `<div class="dmini" id="miniMap"></div>
      <div class="row-between"><span class="small muted mono">${i.lat.toFixed(5)}, ${i.lng.toFixed(5)}${i.accuracy ? ` · ±${Math.round(i.accuracy)} m` : ''} · ${ago(i.locationAt)}</span>
      <a class="btn ghost sm" href="${dir}" target="_blank" rel="noopener">${icon('nav', 'sm')} Directions</a></div>`
    : `<div class="info alert"><small>Location</small><b>No GPS fix — citizen's home district: ${esc(i.district || 'unknown')}. Call them.</b></div>`}
    <div class="row-between">
      <div><span class="section-title">Caller</span><h3 style="font-size:18px;margin-top:4px">${esc(c.name || 'Unknown')}</h3></div>
      ${c.phone ? `<a class="btn sos sm" href="tel:${esc(c.phone)}">${icon('phone', 'sm')} Call ${esc(c.phone)}</a>` : ''}
    </div>
    <div class="info-grid">
      <div class="info"><small>Age / gender</small><b>${esc([c.age, c.gender].filter(Boolean).join(' · ') || '—')}</b></div>
      <div class="info ${c.bloodGroup ? 'alert' : ''}"><small>Blood group</small><b>${esc(c.bloodGroup || 'Unknown')}</b></div>
      <div class="info wide ${c.allergies ? 'alert' : ''}"><small>Allergies</small><b>${esc(c.allergies || 'None recorded')}</b></div>
      ${c.medicalNotes ? `<div class="info wide"><small>Conditions & medication</small><b>${esc(c.medicalNotes)}</b></div>` : ''}
      ${i.note ? `<div class="info wide"><small>Caller note</small><b>${esc(i.note)}</b></div>` : ''}
      ${(c.contacts || []).length ? `<div class="info wide"><small>Emergency contacts</small><b>${c.contacts.map((x) => `${esc(x.name)}${x.relation ? ` (${esc(x.relation)})` : ''} — <a href="tel:${esc(x.phone)}">${esc(x.phone)}</a>`).join('<br>')}</b></div>` : ''}
    </div>
    ${others.length ? `<div class="stack"><span class="section-title">Also responding</span>${others.map((a) => `
      <div class="svc-row s-${a.service}"><span class="si">${icon(SERVICE_ICON[a.service], 'sm')}</span>
        <div><b>${esc(a.serviceLabel)}</b><small>${esc(a.authorityName || 'No station available')}</small></div>
        <span class="pill ${a.state}">${esc(STATE_LABEL[a.state])}</span></div>`).join('')}</div>` : ''}
    <div class="stack"><span class="section-title">Timeline</span>
      <ol class="tl">${[...i.timeline].reverse().map((e) => `<li><time>${clock(e.at)}</time><span>${esc(e.text)}</span></li>`).join('')}</ol>
    </div>`;

  const act = $('#dActions');
  const open = isOpen(i);
  if (!open) act.innerHTML = '';
  else if (m.state === 'PENDING') act.innerHTML = `<button class="btn ghost lg" data-act="decline">Decline</button><button class="btn sos lg" data-act="accept">${icon('truck')} Accept &amp; dispatch</button>`;
  else if (m.state === 'EN_ROUTE') act.innerHTML = `<button class="btn ghost lg" data-act="false-alarm">False alarm</button><button class="btn primary lg" data-act="arrived">${icon('pin')} Mark arrived</button>`;
  else if (m.state === 'ON_SCENE') act.innerHTML = `<button class="btn ghost lg" data-act="false-alarm">False alarm</button><button class="btn ok lg" data-act="resolve">${icon('check')} Mark complete</button>`;
  else act.innerHTML = '';
  $$('[data-act]', act).forEach((b) => b.addEventListener('click', () => respond(i.id, b.dataset.act, b)));

  if (S.miniMap) { S.miniMap.remove(); S.miniMap = null; }
  if (i.lat != null) {
    S.miniMap = L.map('miniMap', { zoomControl: false, attributionControl: false }).setView([i.lat, i.lng], 15);
    tileLayer(L).addTo(S.miniMap);
    L.marker([i.lat, i.lng], { icon: L.divIcon({ className: '', html: `<div class="map-pin-incident t-${i.type}">${icon(TYPE_ICON[i.type])}</div>`, iconSize: [30, 30], iconAnchor: [4, 30] }) }).addTo(S.miniMap);
    if (S.me.lat != null) {
      L.marker([S.me.lat, S.me.lng], { icon: stationIcon() }).addTo(S.miniMap);
      L.polyline([[S.me.lat, S.me.lng], [i.lat, i.lng]], { weight: 2, dashArray: '6 6', color: '#8a94a6' }).addTo(S.miniMap);
      S.miniMap.fitBounds([[S.me.lat, S.me.lng], [i.lat, i.lng]], { padding: [30, 30], maxZoom: 15 });
    }
  }
}

async function respond(id, action, btn) {
  if (action === 'decline' && !confirm('Decline this alert? It will be sent to the next nearest station.')) return;
  if (action === 'false-alarm' && !confirm('Report this as a false alarm? The incident closes for every service and counts against the caller.')) return;
  btn.disabled = true;
  try {
    const inc = await api(`/api/authority/incidents/${id}/${action}`, { method: 'POST', body: {} });
    if (action === 'decline') { S.incidents.delete(id); closeDrawer(); toast('Alert passed to the next nearest station'); return; }
    S.incidents.set(id, inc);
    stopAlarm();
    toast({ accept: 'Unit dispatched — the citizen can see you are on the way', arrived: 'Marked on scene', resolve: 'Incident complete', 'false-alarm': 'Closed as a false alarm' }[action], { kind: 'ok' });
    renderLive();
    renderDrawer();
  } catch (e) {
    toast(e.message, { kind: 'error' });
    btn.disabled = false;
  }
}

// ---------------------------------------------------------------- alarm
// (alarmTimer is declared at the top)
function alarm(inc) {
  toast(`New ${inc.typeLabel} alert`, { sub: `${inc.citizen?.name || 'Citizen'}${inc.mine?.distanceKm != null ? ` · ${inc.mine.distanceKm} km away` : ''}`, kind: 'error', ms: 8000 });
  if ('Notification' in window && Notification.permission === 'granted' && document.hidden) {
    const n = new Notification(`SOSync: ${inc.typeLabel} emergency`, { body: `${inc.citizen?.name || 'Citizen'} needs help`, icon: '/icons/icon-192.png', tag: `inc-${inc.id}`, requireInteraction: true });
    n.onclick = () => { focus(); openDrawer(inc.id); };
  }
  siren();
}

function siren() {
  if (!S.sound || !S.audio) return;
  stopAlarm();
  const ctx = S.audio;
  let n = 0;
  const beep = () => {
    if (n++ >= 6) return stopAlarm();
    const o = ctx.createOscillator();
    const g = ctx.createGain();
    o.type = 'sawtooth';
    o.frequency.setValueAtTime(n % 2 ? 960 : 720, ctx.currentTime);
    g.gain.setValueAtTime(0.0001, ctx.currentTime);
    g.gain.exponentialRampToValueAtTime(0.15, ctx.currentTime + 0.03);
    g.gain.exponentialRampToValueAtTime(0.0001, ctx.currentTime + 0.42);
    o.connect(g).connect(ctx.destination);
    o.start();
    o.stop(ctx.currentTime + 0.45);
  };
  beep();
  alarmTimer = setInterval(beep, 480);
}
function stopAlarm() { clearInterval(alarmTimer); alarmTimer = null; }

$('#soundBtn').addEventListener('click', async () => {
  S.sound = !S.sound;
  if (S.sound) {
    S.audio = S.audio || new (window.AudioContext || window.webkitAudioContext)();
    await S.audio.resume();
    siren();
    setTimeout(stopAlarm, 900);
  } else stopAlarm();
  $('#soundBtn').innerHTML = S.sound ? `${icon('sound', 'sm')} <span>Alert sound on</span>` : `${icon('mute', 'sm')} <span>Enable alert sound</span>`;
});

// -------------------------------------------------------------- reports
async function renderReports() {
  const [st, all] = await Promise.all([api('/api/authority/stats'), api('/api/authority/incidents?scope=all')]);
  $('#rTotal').textContent = st.total;
  $('#rResolved').textContent = st.byStatus.RESOLVED;
  $('#rCancelled').textContent = st.byStatus.CANCELLED;
  $('#rAvg').textContent = st.avgResponseSec == null ? '—' : st.avgResponseSec < 90 ? `${st.avgResponseSec}s` : `${Math.round(st.avgResponseSec / 60)}m`;

  // donut
  const colors = { NEW: 'var(--sos)', DISPATCHED: 'var(--warn)', ON_SCENE: 'var(--info)', RESOLVED: 'var(--ok)', CANCELLED: 'var(--ink-3)' };
  const entries = Object.entries(st.byStatus);
  const total = entries.reduce((s, [, v]) => s + v, 0);
  let acc = 0;
  const R = 54, C = 2 * Math.PI * R;
  const arcs = total ? entries.filter(([, v]) => v).map(([k, v]) => {
    const len = (v / total) * C;
    const seg = `<circle r="${R}" cx="70" cy="70" fill="none" stroke="${colors[k]}" stroke-width="18" stroke-dasharray="${len} ${C - len}" stroke-dashoffset="${-acc}"/>`;
    acc += len;
    return seg;
  }).join('') : `<circle r="${R}" cx="70" cy="70" fill="none" stroke="var(--surface-2)" stroke-width="18"/>`;
  $('#chStatus').innerHTML = `<div class="donut-wrap">
    <svg width="140" height="140" viewBox="0 0 140 140" role="img" aria-label="Incidents by status"><g transform="rotate(-90 70 70)">${arcs}</g>
      <text x="70" y="68" text-anchor="middle" font-size="26" font-weight="700" fill="currentColor" font-family="JetBrains Mono, monospace">${total}</text>
      <text x="70" y="88" text-anchor="middle" font-size="11" fill="var(--ink-3)">incidents</text></svg>
    <div class="legend">${entries.map(([k, v]) => `<span><i style="background:${colors[k]}"></i>${esc(STATE_LABEL[k] || k)}<b>${v}</b></span>`).join('')}</div></div>`;

  // by type
  const tmax = Math.max(1, ...Object.values(st.byType));
  $('#chType').innerHTML = Object.entries(st.byType).map(([k, v]) => {
    const t = S.meta.types.find((x) => x.code === k);
    return `<div class="hbar t-${k}"><span>${esc(t?.label || k)}</span><div class="track"><div class="fill" style="width:${(v / tmax) * 100}%;background:var(--c)"></div></div><b>${v}</b></div>`;
  }).join('');

  // last 14 days
  const dmax = Math.max(1, ...st.last14Days);
  $('#chDays').innerHTML = `<div class="cols">${st.last14Days.map((v, idx) => {
    const d = new Date(Date.now() - (13 - idx) * 86400000);
    return `<div class="col"><div class="bar ${v ? '' : 'zero'}" style="height:${Math.max(2, (v / dmax) * 100)}%">${v ? `<span>${v}</span>` : ''}</div><small>${d.getDate()}/${d.getMonth() + 1}</small></div>`;
  }).join('')}</div>`;

  const tb = $('#allTable tbody');
  tb.innerHTML = all.length ? all.map((i) => `<tr data-id="${i.id}">
    <td class="mono">${i.id}</td><td>${esc(i.typeLabel)}</td><td>${esc(i.citizen?.name || '—')}</td>
    <td>${dateTime(i.createdAt)}</td><td class="mono">${i.mine?.distanceKm != null ? `${i.mine.distanceKm} km` : '—'}</td>
    <td><span class="pill ${i.mine?.state}">${esc(STATE_LABEL[i.mine?.state] || '—')}</span></td>
    <td><span class="pill ${i.status}">${esc(STATE_LABEL[i.status])}</span></td></tr>`).join('')
    : '<tr><td colspan="7" class="muted">No incidents yet.</td></tr>';
  $$('tr[data-id]', tb).forEach((r) => r.addEventListener('click', () => {
    const inc = all.find((x) => x.id === +r.dataset.id);
    S.incidents.set(inc.id, inc);
    openDrawer(inc.id);
  }));
}

// -------------------------------------------------------------- station
function renderStationPage() {
  const f = $('#stationForm');
  $('#sDistrict').innerHTML = S.meta.districts.map((d) => `<option ${d === S.me.district ? 'selected' : ''}>${esc(d)}</option>`).join('');
  for (const k of ['name', 'phone', 'email', 'address', 'totalUnits']) f[k].value = S.me[k] ?? '';
  updateCoords();
  if (!S.stationMap) {
    S.stationMap = L.map('stationMap').setView(S.me.lat != null ? [S.me.lat, S.me.lng] : [23.78, 90.4], 14);
    tileLayer(L).addTo(S.stationMap);
    S.stationMap.on('click', (e) => saveLocation(e.latlng.lat, e.latlng.lng));
  }
  placeStationPin();
  setTimeout(() => S.stationMap.invalidateSize(), 60);
  renderFleet();
}

function placeStationPin() {
  if (S.me.lat == null) return;
  if (!S.stationPin) {
    S.stationPin = L.marker([S.me.lat, S.me.lng], { icon: stationIcon(), draggable: true }).addTo(S.stationMap);
    S.stationPin.on('dragend', () => { const p = S.stationPin.getLatLng(); saveLocation(p.lat, p.lng); });
  } else S.stationPin.setLatLng([S.me.lat, S.me.lng]);
}

function updateCoords() {
  $('#stCoords').textContent = S.me.lat != null ? `${S.me.lat.toFixed(5)}, ${S.me.lng.toFixed(5)}` : 'Not set — alerts route by district only';
}

async function saveLocation(lat, lng) {
  try {
    S.me = await api('/api/me', { method: 'PUT', body: { lat, lng } });
    placeStationPin();
    updateCoords();
    fitted = false;
    drawMap();
    toast('Station location saved', { kind: 'ok' });
  } catch (e) { toast(e.message, { kind: 'error' }); }
}

$('#stLocate').addEventListener('click', () => {
  if (!navigator.geolocation) return toast('Location not supported here', { kind: 'error' });
  navigator.geolocation.getCurrentPosition((p) => { saveLocation(p.coords.latitude, p.coords.longitude); S.stationMap.setView([p.coords.latitude, p.coords.longitude], 15); },
    () => toast('Could not get location', { kind: 'error' }), { enableHighAccuracy: true, timeout: 15000 });
});

$('#stationForm').addEventListener('submit', async (e) => {
  e.preventDefault();
  const f = e.target;
  const err = $('#stationError');
  try {
    S.me = await api('/api/me', { method: 'PUT', body: { name: f.name.value, phone: f.phone.value, email: f.email.value, address: f.address.value, district: f.district.value, totalUnits: +f.totalUnits.value } });
    err.classList.add('hidden');
    renderStation();
    renderFleet();
    renderLive();
    toast('Station saved', { kind: 'ok' });
  } catch (x) { err.textContent = x.message; err.classList.remove('hidden'); }
});

function renderFleet() {
  const c = counts();
  const total = S.me.totalUnits;
  const free = Math.max(0, total - c.EN_ROUTE - c.ON_SCENE);
  const seg = [['Free', free, 'var(--ok)'], ['En route', c.EN_ROUTE, 'var(--warn)'], ['On scene', c.ON_SCENE, 'var(--info)']];
  $('#fleetBar').innerHTML = seg.map(([, v, col]) => `<i style="width:${(v / total) * 100}%;background:${col}"></i>`).join('');
  $('#fleetLegend').innerHTML = seg.map(([l, v, col]) => `<span><i style="background:${col}"></i>${l} <b class="mono">${v}</b></span>`).join('');
}

// ---------------------------------------------------------------- pages
function go(page) {
  S.page = page;
  $$('[data-page]').forEach((b) => (b.dataset.page === page ? b.setAttribute('aria-current', 'page') : b.removeAttribute('aria-current')));
  $$('.page').forEach((p) => p.classList.add('hidden'));
  $(`#page-${page}`).classList.remove('hidden');
  if (page === 'live') { renderLive(); setTimeout(() => S.map.invalidateSize(), 60); }
  if (page === 'reports') renderReports().catch((e) => toast(e.message, { kind: 'error' }));
  if (page === 'station') renderStationPage();
  scrollTo({ top: 0 });
}
$$('[data-page]').forEach((b) => b.addEventListener('click', () => go(b.dataset.page)));
$$('[data-filter]').forEach((b) => b.addEventListener('click', () => {
  S.filter = b.dataset.filter;
  $$('[data-filter]').forEach((x) => x.classList.toggle('on', x === b));
  renderLive();
}));
$('#logoutBtn').addEventListener('click', logout);

setInterval(() => { if (S.page === 'live') renderLive(); }, 30000);


// --------------------------------------------------------- trust flags
const FLAG_TEXT = {
  UNVERIFIED_PHONE: ['Unverified phone', 'The caller has not confirmed their phone number. Treat as genuine until proven otherwise.'],
  REPEAT_FALSE_ALARMS: ['Repeat false alarms', 'This caller has several cancelled or false-alarm reports. Call them to confirm.'],
};
function flagTags(i) {
  const f = (i.flags || []).filter((x) => FLAG_TEXT[x]);
  return f.length ? `<span class="flags">${f.map((x) => `<span class="pill FAILED">${esc(FLAG_TEXT[x][0])}</span>`).join('')}</span>` : '';
}
function flagNotes(i) {
  return (i.flags || []).filter((x) => FLAG_TEXT[x]).map((x) => `<div class="info wide alert"><small>${esc(FLAG_TEXT[x][0])}</small><b>${esc(FLAG_TEXT[x][1])}</b></div>`).join('');
}

// Live "time left to accept" on new alerts.
setInterval(() => {
  $$('[data-deadline]').forEach((el) => {
    const s = Math.max(0, Math.round((+el.dataset.deadline - Date.now()) / 1000));
    el.textContent = s ? `${s}s to accept` : 'moving to next station…';
    el.classList.toggle('urgent', s <= 15);
  });
}, 1000);

// ------------------------------------------------- approval gate
function showGate() {
  S.page = 'gate';
  const suspended = S.me.status === 'SUSPENDED';
  // Hide (don't delete) the normal pages so the rest of the script can still wire them up.
  $$('.content > .page').forEach((p) => p.classList.add('hidden'));
  document.querySelector('.content').insertAdjacentHTML('afterbegin', `
    <section class="gate">
      <span class="gate-icon">${icon(suspended ? 'alert' : 'clock', 'lg')}</span>
      <h1>${suspended ? 'This station is suspended' : 'Waiting for approval'}</h1>
      <p class="lead muted">${suspended
        ? 'The SOSync control room has paused emergency dispatches to this station. Contact SOSync to restore access.'
        : `Thanks for registering <b>${esc(S.me.name)}</b>. The SOSync control room checks every station before it can receive emergencies, so citizens only ever reach real responders. This page will update by itself the moment you are approved.`}</p>
      ${suspended ? '' : `<ul class="gate-list">
        <li>${S.me.lat != null ? icon('check', 'sm') : icon('alert', 'sm')} Station location ${S.me.lat != null ? 'set' : 'missing: set it under Fleet &amp; station once approved'}</li>
        <li>${icon('check', 'sm')} Direct line ${esc(S.me.phone || '')}</li>
        <li>${icon('check', 'sm')} ${esc(String(S.me.totalUnits))} units in fleet</li></ul>`}
    </section>`);
  document.querySelector('.side-nav').classList.add('hidden');
  document.querySelector('.mobile-nav')?.classList.add('hidden');
}

// ------------------------------------------------------- push alerts
async function setupPushButton() {
  const btn = $('#pushBtn');
  if (!btn) return;
  if (!pushSupported()) { btn.classList.add('hidden'); return; }
  const on = await pushActive();
  const paint = (v) => { btn.innerHTML = v ? `${icon('bell', 'sm')} <span>Phone alerts on</span>` : `${icon('bell', 'sm')} <span>Alert my phone too</span>`; btn.disabled = v; };
  paint(on);
  btn.addEventListener('click', async () => {
    try { await enablePush(); paint(true); toast('This device will get alerts even when the dashboard is closed', { kind: 'ok' }); }
    catch (e) { toast(e.message, { kind: 'error', ms: 7000 }); }
  });
}

// Opened from a push notification: /dashboard?incident=12
const wanted = +new URLSearchParams(location.search).get('incident');
if (wanted && S.incidents.has(wanted)) openDrawer(wanted);
