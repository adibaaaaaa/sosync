import {
  api, live, toast, icon, hydrateIcons, $, $$, esc, ago, clock, dateTime, tileLayer,
  TYPE_ICON, SERVICE_ICON, STATE_LABEL, isTouchPhone, registerSW, logout, ApiError,
  enablePush, pushSupported, pushActive,
} from '/js/core.js';

/* global L */

const S = {
  me: null,
  meta: null,
  fix: null,          // { lat, lng, accuracy, at }
  gpsState: 'searching',
  active: null,       // incident shown in the active view
  viewingPast: false,
  lastSent: null,     // last location pushed to the server
  map: null,
  layers: null,
  guideFor: null,
  tab: 'home',
};

// ------------------------------------------------------------------ boot
let cd = null;
let pendingType = null;
hydrateIcons();
registerSW();

try {
  S.me = await api('/api/me');
} catch (e) {
  if (e instanceof ApiError && e.status === 401) location.replace('/login?next=/app');
  else document.body.innerHTML = `<p style="padding:24px">Could not reach SOSync. <a href="tel:999">Call 999</a> if this is an emergency.</p>`;
  throw e;
}
if (S.me.role === 'authority') location.replace('/dashboard');
S.meta = await api('/api/meta');

renderHeader();
renderTypes();
renderContactsCard();
renderBanners();
setHotline();
startGps();
setupInstall();
setupOffline();
$('#boot').classList.add('gone');

live('/api/stream', {
  'incident.new': onIncident,
  'incident.update': onIncident,
  'incident.location': onIncident,
});

const mine = await api('/api/incidents').catch(() => []);
const open = mine.find((i) => i.status !== 'RESOLVED' && i.status !== 'CANCELLED');
if (open) showActive(open);

// --------------------------------------------------------------- header
function renderHeader() {
  const h = new Date().getHours();
  $('#greet').textContent = h < 5 ? 'Stay safe tonight' : h < 12 ? 'Good morning' : h < 17 ? 'Good afternoon' : 'Good evening';
  $('#userName').textContent = (S.me.name || S.me.username).split(' ')[0];
}

function setHotline() {
  const n = S.meta.hotline || '999';
  $$('.hl-num').forEach((el) => (el.textContent = n));
  $('#hotline').href = `tel:${n}`;
  $('#callBig').href = `tel:${n}`;
}

// ----------------------------------------------------------------- GPS
function startGps() {
  const chip = $('#gpsChip');
  if (!('geolocation' in navigator)) return setGps('bad', 'No GPS');
  if (!window.isSecureContext) return setGps('bad', 'GPS needs HTTPS');
  navigator.geolocation.watchPosition(
    (p) => {
      S.fix = { lat: p.coords.latitude, lng: p.coords.longitude, accuracy: Math.round(p.coords.accuracy), at: Date.now() };
      const a = S.fix.accuracy;
      setGps(a <= 50 ? 'good' : a <= 500 ? 'fair' : 'bad', a < 1000 ? `GPS ±${a} m` : `GPS ±${(a / 1000).toFixed(1)} km`);
      pushLocation();
      if (S.active && S.map) drawMap(S.active);
    },
    (err) => {
      if (err.code === 1) setGps('bad', 'Location off');
      else setGps('searching', 'Searching GPS…');
    },
    { enableHighAccuracy: true, maximumAge: 10000, timeout: 25000 },
  );
  chip.addEventListener('click', () => {
    if (S.gpsState === 'bad') {
      toast('Turn on location for SOSync', { sub: 'Responders use it to find you. Allow location in your browser settings, then reload.', ms: 7000 });
    } else if (S.fix) {
      toast(`Your location is shared only when you send an alert`, { sub: `${S.fix.lat.toFixed(5)}, ${S.fix.lng.toFixed(5)} · ±${S.fix.accuracy} m` });
    }
  });
}

function setGps(state, text) {
  S.gpsState = state;
  const chip = $('#gpsChip');
  chip.className = `gps-chip ${state}`;
  $('#gpsText').textContent = text;
}

function metres(a, b) {
  const r = 6371000, toR = Math.PI / 180;
  const dLat = (b.lat - a.lat) * toR, dLng = (b.lng - a.lng) * toR;
  const x = Math.sin(dLat / 2) ** 2 + Math.cos(a.lat * toR) * Math.cos(b.lat * toR) * Math.sin(dLng / 2) ** 2;
  return 2 * r * Math.asin(Math.sqrt(x));
}

/** Stream location to responders while an emergency is open (every 15 m or 15 s). */
async function pushLocation() {
  const inc = S.active;
  if (!inc || S.viewingPast || !isOpen(inc) || !S.fix) return;
  const last = S.lastSent;
  if (last && metres(last, S.fix) < 15 && Date.now() - last.at < 15000) return;
  S.lastSent = { ...S.fix };
  try { await api(`/api/incidents/${inc.id}/location`, { method: 'POST', body: S.fix }); } catch { S.lastSent = last; }
}

// ---------------------------------------------------------------- home
function servicesOf(code) {
  const t = S.meta.types.find((x) => x.code === code);
  return t ? t.services.map((s) => S.meta.services[s].label) : [];
}

function renderTypes() {
  const box = $('#types');
  box.innerHTML = S.meta.types.filter((t) => t.code !== 'SOS').map((t) => `
    <button class="type-btn t-${t.code}" type="button" data-type="${t.code}">
      <span class="ti">${icon(TYPE_ICON[t.code], 'lg')}</span>
      <b>${esc(t.label)}</b>
      <small>${esc(servicesOf(t.code).join(' + '))}</small>
    </button>`).join('');
  $$('[data-type]').forEach((b) => b.addEventListener('click', () => startCountdown(b.dataset.type)));
}

function initials(name) {
  return (name || '?').split(/\s+/).map((w) => w[0]).slice(0, 2).join('').toUpperCase();
}

function renderContactsCard() {
  const c = S.me.contacts || [];
  $('#ccAvatars').innerHTML = c.length
    ? c.slice(0, 3).map((x) => `<span>${esc(initials(x.name))}</span>`).join('')
    : `<span class="empty">${icon('plus', 'sm')}</span>`;
  $('#ccTitle').textContent = c.length ? `${c.length} emergency contact${c.length > 1 ? 's' : ''}` : 'Add emergency contacts';
  $('#ccSub').textContent = c.length ? `${c.map((x) => x.name).join(', ')} will be texted and called` : 'Family is alerted automatically when you press SOS';
}
$('#contactsCard').addEventListener('click', () => { switchTab('profile'); setTimeout(() => $('#contactsSection').scrollIntoView({ behavior: 'smooth' }), 50); });

// ------------------------------------------------------------ countdown
// (cd is declared at the top)

function startCountdown(type) {
  if (S.active && isOpen(S.active) && !S.viewingPast) { switchTab('home'); return; }
  const t = S.meta.types.find((x) => x.code === type);
  const total = Math.max(3, S.me.countdown || 10);
  let left = total;
  const overlay = $('#countdown');
  $('#cdKicker').textContent = type === 'SOS' ? 'Sending SOS alert' : `Sending ${t.label} alert`;
  $('#cdTitle').textContent = 'Tap Cancel if this was a mistake';
  const contacts = S.me.contacts || [];
  $('#cdList').innerHTML = [
    `${icon('sos', 'sm')} Alerting ${esc(servicesOf(type).join(', '))}`,
    `${icon('pin', 'sm')} ${S.fix ? `Sharing your GPS location (±${S.fix.accuracy} m)` : 'Sharing your location as soon as GPS locks'}`,
    contacts.length ? `${icon('users', 'sm')} Texting &amp; calling ${esc(contacts.map((c) => c.name).join(', '))}` : `${icon('users', 'sm')} No emergency contacts yet`,
  ].map((x) => `<li>${x}</li>`).join('');
  const bar = $('#cdBar');
  const tick = () => {
    $('#cdNum').textContent = left;
    bar.style.strokeDashoffset = String(339.3 * (1 - left / total));
    navigator.vibrate?.(120);
  };
  overlay.classList.remove('hidden');
  bar.style.transition = 'none';
  bar.style.strokeDashoffset = '0';
  requestAnimationFrame(() => { bar.style.transition = ''; tick(); });
  $('#cdCancel').focus();
  cd = { type, timer: setInterval(() => { left -= 1; if (left <= 0) fire(false); else tick(); }, 1000) };
}

function stopCountdown() {
  if (!cd) return;
  clearInterval(cd.timer);
  cd = null;
  $('#countdown').classList.add('hidden');
}

function fire(fromTap) {
  if (!cd) return;
  const type = cd.type;
  stopCountdown();
  navigator.vibrate?.([300, 100, 300]);
  send(type, fromTap);
}

$('#cdCancel').addEventListener('click', () => { stopCountdown(); toast('Alert cancelled', { sub: 'Nothing was sent.' }); });
$('#cdNow').addEventListener('click', () => fire(true));
document.addEventListener('keydown', (e) => { if (e.key === 'Escape' && cd) $('#cdCancel').click(); });
$('#sosBtn').addEventListener('click', () => startCountdown('SOS'));

// ----------------------------------------------------------------- send
// (pendingType is declared at the top)

async function send(type, fromTap) {
  pendingType = type;
  try {
    const inc = await api('/api/incidents', { method: 'POST', body: { type, ...(S.fix || {}) } });
    S.lastSent = S.fix ? { ...S.fix } : null;
    showActive(inc);
    toast('Alert sent', { sub: 'Responders and your contacts have been notified.', kind: 'ok' });
    afterSend(inc, fromTap);
  } catch (e) {
    if (e.status === 401) return location.replace('/login?next=/app');
    // 0 = no connection; 403/429 = account blocked or rate-limited. Every path ends at 999.
    showFallback(e.status ? e.message : null);
  }
}

/** Open the dialer and start the voice guide. */
function afterSend(inc, fromTap) {
  if (S.me.voiceGuide) playVoice(inc);
  if (S.me.autoDial && isTouchPhone()) {
    // Browsers only open the dialer from a recent tap; if blocked, the big Call button is right there.
    setTimeout(() => { location.href = `tel:${S.meta.hotline || '999'}`; }, fromTap ? 300 : 900);
  }
}

function smsLink(inc) {
  const nums = (S.me.contacts || []).map((c) => c.phone).join(',');
  const pos = inc?.lat != null ? inc : S.fix;
  const where = pos ? `https://maps.google.com/?q=${pos.lat.toFixed(6)},${pos.lng.toFixed(6)}` : 'location unavailable';
  const body = `EMERGENCY: I need help. My location: ${where}${inc?.trackingUrl ? `\nLive status: ${inc.trackingUrl}` : ''}`;
  return `sms:${nums}?&body=${encodeURIComponent(body)}`;
}

function showFallback(message) {
  const fb = $('#fallback');
  $('#fbTitle').textContent = message ? 'Alert not sent' : 'Couldn’t reach SOSync';
  $('#fallback .fb-sub').textContent = message || 'Your phone has no connection to the server. Call for help directly:';
  $('#fbRetry').classList.toggle('hidden', !!message);
  $('#fbSms').href = smsLink(null);
  $('#fbSms').classList.toggle('hidden', !(S.me.contacts || []).length);
  fb.classList.remove('hidden');
}
$('#fbClose').addEventListener('click', () => $('#fallback').classList.add('hidden'));
$('#fbRetry').addEventListener('click', () => { $('#fallback').classList.add('hidden'); if (pendingType) send(pendingType, true); });

// --------------------------------------------------------------- active
function isOpen(i) { return i.status !== 'RESOLVED' && i.status !== 'CANCELLED'; }

function onIncident(inc) {
  if (S.active && S.active.id === inc.id) {
    const before = S.active;
    S.active = inc;
    announceChanges(before, inc);
    if (S.tab === 'home' || S.viewingPast) renderActive();
  } else if (isOpen(inc) && !S.viewingPast) {
    showActive(inc);
  }
}

function announceChanges(a, b) {
  for (const x of b.assignments) {
    const prev = a.assignments.find((y) => y.service === x.service);
    if (!prev || prev.state === x.state) continue;
    if (x.state === 'EN_ROUTE') { toast(`${x.serviceLabel} is on the way`, { sub: `${x.authorityName}${x.etaMin ? ` · about ${x.etaMin} min` : ''}`, kind: 'ok', ms: 6000 }); navigator.vibrate?.([200, 80, 200]); }
    if (x.state === 'ON_SCENE') { toast(`${x.serviceLabel} has arrived`, { sub: 'Look out for the responders.', kind: 'ok', ms: 6000 }); navigator.vibrate?.([400]); }
  }
  if (a.status !== b.status && b.status === 'RESOLVED') toast('Emergency resolved', { sub: 'Take care. 🏥', kind: 'ok' });
}

function showActive(inc, past = false) {
  S.active = inc;
  S.viewingPast = past;
  S.tab = 'home';
  setTabs('home');
  $$('.view').forEach((v) => v.classList.add('hidden'));
  $('#view-active').classList.remove('hidden');
  renderActive();
  scrollTo({ top: 0 });
}

function leaveActive() {
  S.active = null;
  S.viewingPast = false;
  S.guideFor = null;
  switchTab('home');
}

function heroText(inc) {
  const moving = inc.assignments.filter((a) => a.state === 'EN_ROUTE');
  const eta = moving.map((a) => a.etaMin).filter(Boolean).sort((x, y) => x - y)[0];
  switch (inc.status) {
    case 'NEW': if (inc.escalated) return ['Call 999 now', 'No station has accepted yet. The SOSync control room has been alerted and is dispatching by hand.'];
      return ['Alerting responders…', inc.guide?.tagline || 'Your alert is being routed to the nearest stations.'];
    case 'DISPATCHED': return ['Help is on the way', `${moving.map((a) => a.authorityName).join(' & ')}${eta ? ` · about ${eta} min away` : ''}`];
    case 'ON_SCENE': return ['Responders have arrived', 'Have you received help? Tap “I’m safe” once you have.'];
    case 'RESOLVED': return ['You’re safe', `Resolved ${ago(inc.closedAt)}. Take care.`];
    default: return ['Alert cancelled', `Cancelled ${ago(inc.closedAt)}. Responders were told to stand down.`];
  }
}

function renderActive() {
  const inc = S.active;
  if (!inc) return;
  const open = isOpen(inc);
  const t = S.meta.types.find((x) => x.code === inc.type);
  const hero = $('#statusHero');
  hero.className = `status-hero ${{ DISPATCHED: 'dispatched', ON_SCENE: 'onscene', RESOLVED: 'resolved', CANCELLED: 'cancelled' }[inc.status] || (inc.escalated ? 'escalated' : '')}`;
  $('#shType').innerHTML = `${icon(TYPE_ICON[inc.type], 'sm')} ${esc(t?.label || inc.type)} · ${clock(inc.createdAt)}`;
  $('#shPill').classList.toggle('hidden', !open);
  const [title, sub] = heroText(inc);
  $('#shTitle').textContent = title;
  $('#shSub').textContent = sub;
  const st = inc.assignments.map((a) => a.state);
  const step = inc.status === 'RESOLVED' ? 3 : st.some((s) => s === 'ON_SCENE' || s === 'DONE') ? 2 : st.includes('EN_ROUTE') ? 1 : 0;
  $$('#progress span').forEach((s) => {
    const n = +s.dataset.step;
    s.classList.toggle('on', n <= step && inc.status !== 'CANCELLED');
    s.classList.toggle('now', n === step && open);
  });
  $('#callBig').classList.toggle('hidden', !open);

  // responders
  $('#responders').innerHTML = inc.assignments.map((a) => {
    const meta = a.state === 'UNAVAILABLE'
      ? `No ${esc(a.serviceLabel.toLowerCase())} station on SOSync nearby — call ${esc(S.meta.hotline)}`
      : `${esc(a.authorityName)}${a.distanceKm != null ? ` · ${a.distanceKm} km` : ''}`;
    const eta = a.state === 'EN_ROUTE' && a.etaMin ? `<span class="eta">~${a.etaMin} min</span>` : '';
    const phone = a.authorityPhone || (a.state === 'UNAVAILABLE' ? S.meta.hotline : null);
    return `<div class="resp s-${a.service}">
      <span class="ri">${icon(SERVICE_ICON[a.service], 'lg')}</span>
      <div><b>${esc(a.serviceLabel)}</b><small>${meta}</small>
        <small><span class="pill ${a.state}">${a.state === 'PENDING' ? '<span class="dot"></span>' : ''}${esc(STATE_LABEL[a.state])}</span>${eta}</small></div>
      ${phone && open ? `<a class="call" href="tel:${esc(phone)}" aria-label="Call ${esc(a.authorityName || 'emergency')}">${icon('phone')}</a>` : '<span></span>'}
    </div>`;
  }).join('');
  $('#locAge').textContent = inc.locationAt ? `Location updated ${ago(inc.locationAt)}` : '';

  // contacts
  const contacts = S.me.contacts || [];
  const byPerson = new Map();
  for (const n of inc.notices) {
    const k = n.to;
    if (!byPerson.has(k)) byPerson.set(k, { name: n.name, to: n.to, items: [] });
    byPerson.get(k).items.push(n);
  }
  let html = '';
  if (byPerson.size) {
    html = [...byPerson.values()].map((p) => `<div class="notice">
      <span class="av">${esc(initials(p.name))}</span>
      <div><b>${esc(p.name)}</b><small class="mono">${esc(p.to)}</small>
      <span class="pills">${p.items.map((n) => `<span class="pill ${n.status}" title="${esc(n.detail || '')}">${n.channel === 'SMS' ? 'SMS' : 'Call'} ${n.status === 'SENT' ? '✓' : n.status === 'FAILED' ? '✕' : '· demo'}</span>`).join('')}</span></div>
    </div>`).join('');
  } else if (contacts.length && open) {
    html = `<div class="empty-box">Alerting ${esc(contacts.map((c) => c.name).join(', '))}…</div>`;
  } else if (!contacts.length) {
    html = `<div class="empty-box">No emergency contacts yet. Add them in Profile so family is alerted next time.</div>`;
  }
  $('#notices').innerHTML = html;
  $('#smsFallback').href = smsLink(inc);
  $('#smsFallback').classList.toggle('hidden', !contacts.length || !open);

  renderGuide(inc);
  $('#timeline').innerHTML = [...inc.timeline].reverse().map((e) => `<li>${esc(e.text)}<time>${clock(e.at)}</time></li>`).join('');

  // end actions
  $('#safeBtn').classList.toggle('hidden', !open);
  $('#cancelIncBtn').textContent = open ? 'Cancel — this was a false alarm' : 'Back to home';
  $('#safeBtn').classList.toggle('pulse', inc.status === 'ON_SCENE');

  if (!S.map) initMap();
  drawMap(inc);
}

function renderGuide(inc) {
  const g = inc.guide;
  if (!g || S.guideFor === inc.id) return;
  S.guideFor = inc.id;
  // Word-by-word reveal, like the original TodoPage animation.
  let delay = 0;
  const words = (line) => line.split(' ').map((w) => { delay += 0.06; return `<span class="w" style="animation-delay:${delay.toFixed(2)}s">${esc(w)} </span>`; }).join('');
  $('#todo').innerHTML = g.toDo.map((l) => `<li>${words(l)}</li>`).join('');
  $('#nottodo').innerHTML = g.notToDo.map((l) => `<li>${words(l)}</li>`).join('');
  $('#voice').src = g.audio;
}

function playVoice() {
  const a = $('#voice');
  a.currentTime = 0;
  a.play().then(() => setVoiceBtn(true)).catch(() => setVoiceBtn(false));
}
function setVoiceBtn(playing) {
  $('#voiceBtn').innerHTML = playing ? `${icon('mute', 'sm')} Stop voice` : `${icon('sound', 'sm')} Play voice guide`;
}
$('#voiceBtn').addEventListener('click', () => {
  const a = $('#voice');
  if (!a.paused) { a.pause(); setVoiceBtn(false); } else playVoice();
});
$('#voice').addEventListener('ended', () => setVoiceBtn(false));

$('#shareBtn').addEventListener('click', async () => {
  const inc = S.active;
  if (!inc) return;
  const text = `I've raised an emergency on SOSync. Follow my live status:`;
  if (navigator.share) {
    try { await navigator.share({ title: 'SOSync emergency', text, url: inc.trackingUrl }); } catch { /* dismissed */ }
  } else {
    await navigator.clipboard?.writeText(inc.trackingUrl);
    toast('Tracking link copied', { sub: inc.trackingUrl });
  }
});

$('#safeBtn').addEventListener('click', async () => {
  if (!(await confirmDlg('Have you received help?', 'This closes the emergency and tells responders they can stand down.', 'Yes, I’m safe'))) return;
  try { S.active = await api(`/api/incidents/${S.active.id}/resolve`, { method: 'POST', body: {} }); renderActive(); $('#voice').pause(); }
  catch (e) { toast(e.message, { kind: 'error' }); }
});

$('#cancelIncBtn').addEventListener('click', async () => {
  if (!isOpen(S.active)) return leaveActive();
  if (!(await confirmDlg('Cancel this emergency?', 'Responders will be told to stand down. Only do this if you do not need help.', 'Cancel alert'))) return;
  try { S.active = await api(`/api/incidents/${S.active.id}/cancel`, { method: 'POST', body: {} }); renderActive(); $('#voice').pause(); }
  catch (e) { toast(e.message, { kind: 'error' }); }
});

// ------------------------------------------------------------------ map
function initMap() {
  if (!window.L) return;
  S.map = L.map('map', { zoomControl: false, attributionControl: true }).setView([23.78, 90.4], 12);
  tileLayer(L).addTo(S.map);
  S.layers = L.layerGroup().addTo(S.map);
}

function drawMap(inc) {
  if (!S.map) return;
  S.layers.clearLayers();
  const me = isOpen(inc) && !S.viewingPast && S.fix ? S.fix : (inc.lat != null ? inc : null);
  const pts = [];
  if (me) {
    const ll = [me.lat, me.lng];
    pts.push(ll);
    if (me.accuracy) L.circle(ll, { radius: me.accuracy, color: '#e11d2e', weight: 1, fillOpacity: 0.08 }).addTo(S.layers);
    L.marker(ll, { icon: L.divIcon({ className: '', html: '<div class="map-pin-user"></div>', iconSize: [22, 22], iconAnchor: [11, 11] }) }).addTo(S.layers);
    $('#mapLoc').textContent = `${me.lat.toFixed(5)}, ${me.lng.toFixed(5)}${me.accuracy ? ` · ±${Math.round(me.accuracy)} m` : ''}`;
  }
  for (const a of inc.assignments) {
    if (a.stationLat == null || !a.authorityId) continue;
    const ll = [a.stationLat, a.stationLng];
    pts.push(ll);
    L.marker(ll, { icon: L.divIcon({ className: '', html: `<div class="map-pin-station s-${a.service}">${icon(SERVICE_ICON[a.service])}</div>`, iconSize: [30, 30], iconAnchor: [15, 15] }) })
      .bindTooltip(a.authorityName).addTo(S.layers);
    if (me) L.polyline([[me.lat, me.lng], ll], { color: getComputedStyle(document.documentElement).getPropertyValue('--ink-3'), weight: 2, dashArray: '6 6' }).addTo(S.layers);
  }
  if (pts.length > 1) S.map.fitBounds(pts, { padding: [36, 36], maxZoom: 15 });
  else if (pts.length) S.map.setView(pts[0], 15);
  setTimeout(() => S.map.invalidateSize(), 60);
}

// -------------------------------------------------------------- history
async function renderHistory() {
  const box = $('#historyList');
  box.innerHTML = '<div class="empty-box">Loading…</div>';
  const list = await api('/api/incidents').catch(() => []);
  if (!list.length) { box.innerHTML = '<div class="empty-box">No emergencies yet. We hope it stays that way.</div>'; return; }
  box.innerHTML = list.map((i) => {
    const t = S.meta.types.find((x) => x.code === i.type);
    return `<button class="hist" data-id="${i.id}">
      <span class="ti t-${i.type}">${icon(TYPE_ICON[i.type])}</span>
      <span><b>${esc(t?.label || i.type)}</b><small>${dateTime(i.createdAt)} · ${i.assignments.map((a) => a.serviceLabel).join(', ')}</small></span>
      <span class="pill ${i.status}">${esc(STATE_LABEL[i.status] || i.status)}</span>
    </button>`;
  }).join('');
  $$('.hist', box).forEach((b) => b.addEventListener('click', () => {
    const inc = list.find((x) => x.id === +b.dataset.id);
    S.guideFor = null;
    showActive(inc, !isOpen(inc));
  }));
}

// -------------------------------------------------------------- profile
function fillProfile() {
  const f = $('#profileForm');
  $('#pDistrict').innerHTML = '<option value="">—</option>' + S.meta.districts.map((d) => `<option>${esc(d)}</option>`).join('');
  for (const k of ['name', 'phone', 'email', 'gender', 'age', 'district', 'nid', 'bloodGroup', 'allergies', 'medicalNotes']) f[k].value = S.me[k] || '';
  f.autoDial.checked = !!S.me.autoDial;
  f.voiceGuide.checked = !!S.me.voiceGuide;
  f.countdown.value = String([3, 5, 10, 15].reduce((p, c) => (Math.abs(c - S.me.countdown) < Math.abs(p - S.me.countdown) ? c : p), 10));
  $('#contactRows').innerHTML = '';
  (S.me.contacts || []).forEach(addContactRow);
  if (!(S.me.contacts || []).length) addContactRow();
  $('#profileError').classList.add('hidden');
}

function addContactRow(c = {}) {
  const rows = $('#contactRows');
  if (rows.children.length >= 5) return toast('Up to 5 emergency contacts');
  const row = document.createElement('div');
  row.className = 'contact-row';
  row.innerHTML = `
    <label class="field"><span>Name</span><input class="input" data-k="name" value="${esc(c.name || '')}" placeholder="e.g. Ammu"></label>
    <label class="field ph"><span>Phone</span><input class="input" data-k="phone" type="tel" inputmode="tel" value="${esc(c.phone || '')}" placeholder="01XXXXXXXXX"></label>
    <button type="button" class="btn ghost rm" aria-label="Remove contact">${icon('trash', 'sm')}</button>
    <div class="full">
      <input class="input" data-k="relation" value="${esc(c.relation || '')}" placeholder="Relation (optional)" style="max-width:55%">
      <label class="check-inline"><input type="checkbox" data-k="call" ${c.call !== false ? 'checked' : ''}> Also call</label>
    </div>`;
  row.querySelector('.rm').addEventListener('click', () => row.remove());
  rows.append(row);
}
$('#addContact').addEventListener('click', () => addContactRow());

$('#profileForm').addEventListener('submit', async (e) => {
  e.preventDefault();
  const f = e.target;
  const contacts = $$('.contact-row').map((r) => ({
    name: r.querySelector('[data-k=name]').value.trim(),
    phone: r.querySelector('[data-k=phone]').value.trim(),
    relation: r.querySelector('[data-k=relation]').value.trim(),
    call: r.querySelector('[data-k=call]').checked,
  })).filter((c) => c.name || c.phone);
  const body = {
    name: f.name.value, phone: f.phone.value, email: f.email.value, gender: f.gender.value, age: f.age.value,
    district: f.district.value, nid: f.nid.value, bloodGroup: f.bloodGroup.value, allergies: f.allergies.value,
    medicalNotes: f.medicalNotes.value, autoDial: f.autoDial.checked, voiceGuide: f.voiceGuide.checked,
    countdown: +f.countdown.value, contacts,
  };
  const btn = $('#saveProfile');
  btn.disabled = true;
  $$('[aria-invalid]', f).forEach((x) => x.removeAttribute('aria-invalid'));
  try {
    const wasVerified = S.me.phoneVerified;
    S.me = await api('/api/me', { method: 'PUT', body });
    renderBanners();
    if (wasVerified && !S.me.phoneVerified) openVerify(true);
    renderHeader();
    renderContactsCard();
    $('#profileError').classList.add('hidden');
    toast('Profile saved', { kind: 'ok' });
  } catch (err) {
    $('#profileError').textContent = err.message;
    $('#profileError').classList.remove('hidden');
    if (err.field && f[err.field]) f[err.field].setAttribute('aria-invalid', 'true');
  } finally { btn.disabled = false; }
});
$('#logoutBtn').addEventListener('click', logout);

// ----------------------------------------------------------------- tabs
function setTabs(tab) {
  $$('.tabbar button').forEach((b) => (b.dataset.tab === tab ? b.setAttribute('aria-current', 'page') : b.removeAttribute('aria-current')));
}

function switchTab(tab) {
  S.tab = tab;
  setTabs(tab);
  $$('.view').forEach((v) => v.classList.add('hidden'));
  if (tab === 'home') {
    if (S.active && isOpen(S.active) && !S.viewingPast) { $('#view-active').classList.remove('hidden'); renderActive(); }
    else { S.viewingPast = false; $('#view-home').classList.remove('hidden'); }
  }
  if (tab === 'history') { $('#view-history').classList.remove('hidden'); renderHistory(); }
  if (tab === 'profile') { $('#view-profile').classList.remove('hidden'); fillProfile(); }
  scrollTo({ top: 0 });
}
$$('.tabbar button').forEach((b) => b.addEventListener('click', () => {
  if (b.dataset.tab === 'home' && S.viewingPast) { S.viewingPast = false; S.active = null; }
  switchTab(b.dataset.tab);
}));

// ---------------------------------------------------------------- misc
function confirmDlg(title, text, yes) {
  const d = $('#confirmDlg');
  $('#confirmTitle').textContent = title;
  $('#confirmText').textContent = text;
  $('#confirmYes').textContent = yes;
  d.showModal();
  // Resolve from the buttons themselves; the dialog's 'close' event is delayed in background tabs.
  return new Promise((res) => {
    const done = (ok) => (e) => {
      e?.preventDefault();
      d.querySelectorAll('button').forEach((b) => (b.onclick = null));
      d.oncancel = null;
      if (d.open) d.close();
      res(ok);
    };
    d.querySelector('button[value=yes]').onclick = done(true);
    d.querySelector('button[value=no]').onclick = done(false);
    d.oncancel = done(false);
  });
}

function setupInstall() {
  let deferred;
  addEventListener('beforeinstallprompt', (e) => { e.preventDefault(); deferred = e; $('#installCard').classList.remove('hidden'); });
  $('#installCard').addEventListener('click', async () => {
    if (!deferred) return;
    deferred.prompt();
    await deferred.userChoice;
    deferred = null;
    $('#installCard').classList.add('hidden');
  });
}

function setupOffline() {
  const upd = () => $('#offlineNote').classList.toggle('hidden', navigator.onLine);
  addEventListener('online', upd);
  addEventListener('offline', upd);
  upd();
}

// Refresh "x min ago" labels.
setInterval(() => { if (S.active && !$('#view-active').classList.contains('hidden')) $('#locAge').textContent = S.active.locationAt ? `Location updated ${ago(S.active.locationAt)}` : ''; }, 15000);


// ------------------------------------------------------- trust banners
async function renderBanners() {
  const box = $('#banners');
  const out = [];
  if (S.me.suspended) {
    out.push(`<div class="banner danger"><span class="bi">${icon('alert')}</span><b>Your account is suspended</b>
      <small>SOS alerts from this account are paused after repeated false alarms. In an emergency, call ${esc(S.meta.hotline)}.</small></div>`);
  }
  if (!S.me.phoneVerified) {
    out.push(`<div class="banner"><span class="bi">${icon('phone')}</span><b>Verify your phone number</b>
      <small>Responders trust verified callers first. It takes 20 seconds.</small>
      <div class="row"><button class="btn primary sm" data-act="verify">Verify now</button></div></div>`);
  }
  if (pushSupported() && Notification.permission === 'default' && !(await pushActive())) {
    out.push(`<div class="banner"><span class="bi">${icon('bell')}</span><b>Get told when help is on the way</b>
      <small>A notification even if your screen is off.</small>
      <div class="row"><button class="btn ghost sm" data-act="push">Turn on notifications</button></div></div>`);
  } else if (window.Notification?.permission === 'granted') {
    pushActive();
  }
  box.innerHTML = out.join('');
  box.querySelector('[data-act=verify]')?.addEventListener('click', () => openVerify(true));
  box.querySelector('[data-act=push]')?.addEventListener('click', async () => {
    try { await enablePush(); toast('Notifications on', { kind: 'ok' }); renderBanners(); }
    catch (e) { toast(e.message, { kind: 'error', ms: 7000 }); }
  });
}

// ------------------------------------------------------- phone verify
async function openVerify(sendNew) {
  const d = $('#verifyDlg');
  $('#verifyText').textContent = `We sent a 6-digit code by SMS to ${S.me.phone}.`;
  $('#verifyError').classList.add('hidden');
  $('#verifyForm').code.value = '';
  let demo = null;
  try { demo = sessionStorage.getItem('sosync-demo-code'); sessionStorage.removeItem('sosync-demo-code'); } catch { /* private mode */ }
  if (sendNew && !demo) {
    try {
      const r = await api('/api/auth/resend-code', { method: 'POST', body: {} });
      demo = r.demoCode || null;
    } catch (e) { if (e.status !== 429) toast(e.message, { kind: 'error' }); }
  }
  showDemoCode(demo);
  if (!d.open) d.showModal();
  $('#verifyForm').code.focus();
}

function showDemoCode(code) {
  const el = $('#demoCode');
  el.classList.toggle('hidden', !code);
  if (code) el.textContent = `Demo mode (no SMS provider yet): your code is ${code}`;
}

$('#verifyForm').addEventListener('submit', async (e) => {
  e.preventDefault();
  const err = $('#verifyError');
  try {
    S.me = await api('/api/auth/verify-phone', { method: 'POST', body: { code: e.target.code.value } });
    $('#verifyDlg').close();
    toast('Phone verified', { kind: 'ok' });
    renderBanners();
  } catch (x) {
    err.textContent = x.message;
    err.classList.remove('hidden');
  }
});
$('#resendBtn').addEventListener('click', async () => {
  try {
    const r = await api('/api/auth/resend-code', { method: 'POST', body: {} });
    showDemoCode(r.demoCode);
    toast('New code sent');
  } catch (x) { toast(x.message, { kind: 'error' }); }
});
$('#verifyLater').addEventListener('click', () => $('#verifyDlg').close());

if (new URLSearchParams(location.search).get('verify') === '1' && !S.me.phoneVerified) {
  history.replaceState(null, '', '/app');
  openVerify(false);
}
