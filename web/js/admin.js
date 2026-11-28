import {
  api, live, toast, icon, hydrateIcons, $, $$, esc, ago, dateTime, tileLayer,
  TYPE_ICON, SERVICE_ICON, STATE_LABEL, logout, ApiError, enablePush, pushSupported, pushActive,
} from '/js/core.js';

/* global L */

const S = { data: null, page: 'ops', map: null, layer: null, fitted: false };

hydrateIcons();

try {
  const me = await api('/api/me');
  if (me.role !== 'admin') location.replace(me.role === 'authority' ? '/dashboard' : '/app');
} catch (e) {
  if (e instanceof ApiError && e.status === 401) location.replace('/login?next=/admin');
  throw e;
}

S.map = L.map('map').setView([23.78, 90.4], 12);
tileLayer(L).addTo(S.map);
S.layer = L.layerGroup().addTo(S.map);

await load();
live('/api/stream', {
  'incident.new': () => { load(); toast('New emergency', { kind: 'error' }); },
  'incident.update': () => load(),
  'incident.location': () => load(),
  'station.update': () => load(),
  presence: () => load(),
});
setInterval(load, 30000);

async function load() {
  try { S.data = await api('/api/admin/overview'); } catch (e) { toast(e.message, { kind: 'error' }); return; }
  render();
}

function km(a, b) {
  const r = 6371, t = Math.PI / 180;
  const x = Math.sin((b.lat - a.lat) * t / 2) ** 2 + Math.cos(a.lat * t) * Math.cos(b.lat * t) * Math.sin((b.lng - a.lng) * t / 2) ** 2;
  return 2 * r * Math.asin(Math.sqrt(x));
}

function render() {
  const d = S.data;
  const c = d.counts;
  $('#kOpen').textContent = c.open;
  $('#kEsc').textContent = c.escalated;
  $('#kOnline').textContent = `${c.online}/${d.stations.filter((s) => s.status === 'APPROVED').length}`;
  $('#kReview').textContent = c.review;
  $('#kToday').textContent = c.today;
  $('#escCount').textContent = c.escalated;
  $('#escCount').classList.toggle('hidden', !c.escalated);
  $('#reviewCount').textContent = c.review;
  $('#reviewCount').classList.toggle('hidden', !c.review);
  $('#mode').textContent = d.notifications === 'live' ? 'SMS live' : 'SMS demo mode';
  document.title = c.escalated ? `(${c.escalated}) Needs dispatch — SOSync` : 'Control room — SOSync';
  renderOps();
  renderStations();
  renderUsers();
}

// ------------------------------------------------------------- operations
function needsAttention(i) {
  return i.escalated || i.assignments.some((a) => a.state === 'UNAVAILABLE');
}

function stationOptions(i, service) {
  return S.data.stations
    .filter((s) => s.status === 'APPROVED' && s.service === service)
    .map((s) => ({ ...s, dist: i.lat != null && s.lat != null ? km(i, s) : null }))
    .sort((a, b) => (b.online - a.online) || ((a.dist ?? 1e9) - (b.dist ?? 1e9)))
    .map((s) => `<option value="${s.id}">${s.online ? '● ' : '○ '}${esc(s.name)}${s.dist != null ? ` · ${s.dist.toFixed(1)} km` : ''} · ${s.availableUnits} free</option>`)
    .join('');
}

function renderOps() {
  const open = S.data.open;
  const attn = open.filter(needsAttention);
  $('#attn').innerHTML = attn.length ? attn.map((i) => {
    const missing = i.assignments.filter((a) => a.state === 'UNAVAILABLE' || a.state === 'PENDING');
    const svc = (missing[0] || i.assignments[0]).service;
    return `<div class="attn-item">
      <span class="ti t-${i.type}">${icon(TYPE_ICON[i.type], 'lg')}</span>
      <b>#${i.id} ${esc(i.typeLabel)} · ${esc(i.citizen?.name || 'Citizen')}</b>
      <span class="meta">${ago(i.createdAt)} · ${i.lat != null ? `${i.lat.toFixed(4)}, ${i.lng.toFixed(4)}` : `no GPS · ${esc(i.district || '')}`} · call <a href="tel:${esc(i.citizen?.phone || '')}">${esc(i.citizen?.phone || '—')}</a> · waiting on: ${missing.map((a) => esc(a.serviceLabel)).join(', ') || '—'}</span>
      <span class="act">
        <select class="input" data-assign="${i.id}" aria-label="Station to dispatch">${stationOptions(i, svc)}</select>
        <button class="btn sos sm" data-go="${i.id}">Dispatch</button>
        <button class="btn ghost sm" data-close="${i.id}">Close</button>
      </span>
    </div>`;
  }).join('') : `<div class="empty-line">${icon('check', 'sm')} Nothing needs manual dispatch right now.</div>`;

  $$('[data-go]').forEach((b) => b.addEventListener('click', async () => {
    const sel = $(`[data-assign="${b.dataset.go}"]`);
    if (!sel.value) return toast('No approved station for this service', { kind: 'error' });
    b.disabled = true;
    try { await api(`/api/admin/incidents/${b.dataset.go}/assign`, { method: 'POST', body: { authorityId: +sel.value } }); toast('Station alerted', { kind: 'ok' }); load(); }
    catch (e) { toast(e.message, { kind: 'error' }); b.disabled = false; }
  }));
  $$('[data-close]').forEach((b) => b.addEventListener('click', async () => {
    const fa = confirm('Was this a false alarm? OK = false alarm (counts against the caller). Cancel = close as handled.');
    try { await api(`/api/admin/incidents/${b.dataset.close}/close`, { method: 'POST', body: { falseAlarm: fa } }); load(); }
    catch (e) { toast(e.message, { kind: 'error' }); }
  }));

  $('#openList').innerHTML = open.length ? open.map((i) => `
    <div class="inc t-${i.type} ${needsAttention(i) ? 'pending' : ''}">
      <span class="ti">${icon(TYPE_ICON[i.type], 'lg')}</span>
      <b>#${i.id} ${esc(i.typeLabel)} · ${esc(i.citizen?.name || '')}</b>
      <span class="pill ${i.escalated ? 'ESCALATED' : i.status}">${i.escalated ? 'escalated' : esc(STATE_LABEL[i.status])}</span>
      <span class="meta">${ago(i.createdAt)} · ${i.assignments.map((a) => `${esc(a.serviceLabel)}: ${esc(a.authorityName || '—')} (${esc(STATE_LABEL[a.state])})`).join(' · ')}</span>
    </div>`).join('') : '<div class="empty-line">No open emergencies.</div>';

  // map
  S.layer.clearLayers();
  const pts = [];
  for (const s of S.data.stations) {
    if (s.lat == null || s.status !== 'APPROVED') continue;
    L.marker([s.lat, s.lng], { opacity: s.online ? 1 : 0.45, icon: L.divIcon({ className: '', html: `<div class="map-pin-station s-${s.service}">${icon(SERVICE_ICON[s.service])}</div>`, iconSize: [30, 30], iconAnchor: [15, 15] }) })
      .bindTooltip(`${s.name} · ${s.online ? 'online' : 'offline'} · ${s.availableUnits} free`).addTo(S.layer);
  }
  for (const i of open) {
    if (i.lat == null) continue;
    pts.push([i.lat, i.lng]);
    L.marker([i.lat, i.lng], { icon: L.divIcon({ className: '', html: `<div class="map-pin-incident t-${i.type} ${needsAttention(i) ? 'pending' : ''}">${icon(TYPE_ICON[i.type])}</div>`, iconSize: [30, 30], iconAnchor: [4, 30] }) })
      .bindTooltip(`#${i.id} ${i.typeLabel}`).addTo(S.layer);
  }
  if (!S.fitted && pts.length) { S.map.fitBounds(pts.length > 1 ? pts : [pts[0], pts[0]], { padding: [40, 40], maxZoom: 14 }); S.fitted = true; }

  $('#recentTbl tbody').innerHTML = S.data.recent.length ? S.data.recent.map((i) => `<tr>
    <td class="mono">${i.id}</td><td>${esc(i.typeLabel)}</td><td>${esc(i.citizen?.name || '—')}</td><td>${dateTime(i.createdAt)}</td>
    <td><span class="pill ${i.status}">${esc(STATE_LABEL[i.status])}</span></td><td class="muted">${esc(i.closeReason || '')}</td></tr>`).join('')
    : '<tr><td colspan="6" class="muted">Nothing closed in the last 24 hours.</td></tr>';
}

// --------------------------------------------------------------- stations
function renderStations() {
  const order = { REVIEW: 0, APPROVED: 1, SUSPENDED: 2 };
  const rows = [...S.data.stations].sort((a, b) => order[a.status] - order[b.status] || a.name.localeCompare(b.name));
  $('#stationsTbl tbody').innerHTML = rows.map((s) => `<tr>
    <td><span class="dot-on ${s.online ? 'on' : ''}" title="${s.online ? 'Dashboard open now' : `Last seen ${ago(s.lastSeen)}`}"></span></td>
    <td><b>${esc(s.name)}</b><br><span class="faint mono" style="font-size:12px">@${esc(s.username)}${s.lat == null ? ' · no location set' : ''}</span></td>
    <td>${esc(s.institution)}</td><td>${esc(s.district || '—')}</td>
    <td class="mono"><a href="tel:${esc(s.phone)}">${esc(s.phone)}</a></td>
    <td class="mono">${s.availableUnits}/${s.totalUnits}</td>
    <td><span class="pill ${s.status}">${esc(s.status.toLowerCase())}</span></td>
    <td>${s.status !== 'APPROVED' ? `<button class="btn ok sm" data-st="${s.id}" data-a="approve">Approve</button>` : ''}
        ${s.status !== 'SUSPENDED' ? `<button class="btn ghost sm" data-st="${s.id}" data-a="suspend">Suspend</button>` : ''}</td>
  </tr>`).join('') || '<tr><td colspan="8" class="muted">No stations yet.</td></tr>';
  $$('[data-st]').forEach((b) => b.addEventListener('click', async () => {
    if (b.dataset.a === 'suspend' && !confirm('Suspend this station? It stops receiving emergencies and is signed out.')) return;
    try { await api(`/api/admin/stations/${b.dataset.st}/${b.dataset.a}`, { method: 'POST', body: {} }); load(); }
    catch (e) { toast(e.message, { kind: 'error' }); }
  }));
}

// ------------------------------------------------------------------ users
function renderUsers() {
  $('#usersTbl tbody').innerHTML = S.data.users.map((u) => `<tr>
    <td><b>${esc(u.name || u.username)}</b><br><span class="faint mono" style="font-size:12px">@${esc(u.username)}</span></td>
    <td class="mono"><a href="tel:${esc(u.phone)}">${esc(u.phone)}</a></td><td>${esc(u.district || '—')}</td>
    <td>${u.phoneVerified ? '<span class="pill DONE">yes</span>' : '<span class="pill PENDING">no</span>'}</td>
    <td class="mono">${u.falseAlarms}</td><td class="mono">${u.contacts}</td>
    <td>${u.suspended ? '<span class="pill SUSPENDED">suspended</span>' : '<span class="pill">active</span>'}</td>
    <td>${u.suspended ? `<button class="btn ghost sm" data-u="${u.id}" data-a="unsuspend">Restore</button>` : `<button class="btn ghost sm" data-u="${u.id}" data-a="suspend">Suspend</button>`}
        ${u.falseAlarms ? `<button class="btn link" data-u="${u.id}" data-a="reset-false-alarms">Reset count</button>` : ''}</td>
  </tr>`).join('') || '<tr><td colspan="8" class="muted">No citizens yet.</td></tr>';
  $$('[data-u]').forEach((b) => b.addEventListener('click', async () => {
    if (b.dataset.a === 'suspend' && !confirm('Suspend this citizen? Their SOS alerts will be blocked and they will be told to call 999.')) return;
    try { await api(`/api/admin/users/${b.dataset.u}/${b.dataset.a}`, { method: 'POST', body: {} }); load(); }
    catch (e) { toast(e.message, { kind: 'error' }); }
  }));
}

// ------------------------------------------------------------------ chrome
$$('[data-page]').forEach((b) => b.addEventListener('click', () => {
  S.page = b.dataset.page;
  $$('[data-page]').forEach((x) => (x === b ? x.setAttribute('aria-current', 'page') : x.removeAttribute('aria-current')));
  $$('.page').forEach((p) => p.classList.toggle('hidden', p.id !== `page-${S.page}`));
  if (S.page === 'ops') setTimeout(() => S.map.invalidateSize(), 60);
}));
$('#logoutBtn').addEventListener('click', logout);

(async () => {
  const btn = $('#pushBtn');
  if (!pushSupported()) return btn.classList.add('hidden');
  if (await pushActive()) { btn.disabled = true; btn.lastChild.textContent = ' Phone alerts on'; }
  btn.addEventListener('click', async () => {
    try { await enablePush(); btn.disabled = true; btn.lastChild.textContent = ' Phone alerts on'; toast('Escalations will reach this device', { kind: 'ok' }); }
    catch (e) { toast(e.message, { kind: 'error', ms: 7000 }); }
  });
})();
