// Live operations map: signs in through the API gateway, then polls GET /api/v1/ops/drivers every 2 s.
// Tokens live in memory only (never localStorage), so a reload means signing in again.
'use strict';

const CITY = 'blr';
const CENTER = [12.9716, 77.5946];
const POLL_MS = 2000;
const COLORS = { AVAILABLE: '#2f9e44', OFFERED: '#f08c00', ON_TRIP: '#1c7ed6', STALE: '#868e96' };

let accessToken = null;
let refreshToken = null;
let map = null;
let timer = null;
const markers = new Map();   // driver id -> Leaflet circle marker

const $ = (id) => document.getElementById(id);

async function postJson(path, body) {
  const response = await fetch(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
  return { ok: response.ok, status: response.status, body: await response.json().catch(() => ({})) };
}

$('login').addEventListener('submit', async (event) => {
  event.preventDefault();
  const form = new FormData(event.target);
  $('login-error').textContent = '';
  const result = await postJson('/api/v1/auth/login', { email: form.get('email'), password: form.get('password') });
  if (!result.ok) {
    $('login-error').textContent = result.body.detail || 'Sign-in failed.';
    return;
  }
  accessToken = result.body.access_token;
  refreshToken = result.body.refresh_token;
  showDashboard();
});

$('logout').addEventListener('click', async () => {
  if (refreshToken) {
    await postJson('/api/v1/auth/logout', { refreshToken }).catch(() => {});
  }
  signedOut('Signed out.');
});

function showDashboard() {
  $('login').hidden = true;
  $('dashboard').hidden = false;
  $('city').textContent = CITY;
  if (!map) {
    map = L.map('map').setView(CENTER, 12);
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19,
      attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
    }).addTo(map);
  }
  map.invalidateSize();
  poll();
}

function signedOut(message) {
  clearTimeout(timer);
  accessToken = refreshToken = null;
  markers.forEach((m) => m.remove());
  markers.clear();
  $('dashboard').hidden = true;
  $('login').hidden = false;
  $('login-error').textContent = message || '';
}

async function refreshSession() {
  if (!refreshToken) return false;
  const result = await postJson('/api/v1/auth/refresh', { refreshToken });
  if (!result.ok) return false;
  accessToken = result.body.access_token;
  refreshToken = result.body.refresh_token;
  return true;
}

async function poll() {
  clearTimeout(timer);
  try {
    let response = await fetch(`/api/v1/ops/drivers?city=${CITY}`, { headers: { Authorization: `Bearer ${accessToken}` } });
    if (response.status === 401 && await refreshSession()) {
      response = await fetch(`/api/v1/ops/drivers?city=${CITY}`, { headers: { Authorization: `Bearer ${accessToken}` } });
    }
    if (response.status === 401) return signedOut('Session expired. Please sign in again.');
    if (response.status === 403) return signedOut('This account is not an operator.');
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    render(await response.json());
  } catch (error) {
    $('status').textContent = `update failed (${error.message}); retrying…`;
  }
  if (accessToken) timer = setTimeout(poll, POLL_MS);
}

function render(snapshot) {
  const seen = new Set();
  for (const d of snapshot.drivers) {
    seen.add(d.id);
    const color = COLORS[d.status] || '#000';
    let marker = markers.get(d.id);
    if (!marker) {
      marker = L.circleMarker([d.lat, d.lng], { radius: 5, weight: 1, fillOpacity: 0.85 }).addTo(map);
      markers.set(d.id, marker);
    }
    marker.setLatLng([d.lat, d.lng]);
    marker.setStyle({ color, fillColor: color });
    // Text only (never HTML): tooltip content comes from the API.
    const tip = `${d.id.slice(0, 8)} · ${d.status} · ${d.vehicleType}` + (d.tripId ? ` · trip ${d.tripId.slice(0, 8)}` : '');
    if (marker.getTooltip()) marker.setTooltipContent(document.createTextNode(tip));
    else marker.bindTooltip(document.createTextNode(tip));
  }
  for (const [id, marker] of markers) {
    if (!seen.has(id)) {
      marker.remove();
      markers.delete(id);
    }
  }
  const list = $('counts');
  list.replaceChildren();
  for (const status of Object.keys(COLORS)) {
    const item = document.createElement('li');
    const swatch = document.createElement('span');
    swatch.className = 'swatch';
    swatch.style.background = COLORS[status];
    const label = document.createElement('span');
    label.textContent = status.replace('_', ' ').toLowerCase();
    const count = document.createElement('span');
    count.className = 'count';
    count.textContent = String(snapshot.counts[status] ?? 0);
    item.append(swatch, label, count);
    list.append(item);
  }
  $('status').textContent = `${snapshot.drivers.length} drivers · updated ${new Date(snapshot.generatedAt).toLocaleTimeString()}`
    + (snapshot.truncated ? ' · list truncated' : '');
}
