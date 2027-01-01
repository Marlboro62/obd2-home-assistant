// Carte des dangers. L'application envoie les données par window.carte ; la page répond par window.Pont.
import { Map, setWorkerUrl } from './maplibre-gl.mjs'

const pont = window.Pont ?? { pret() {}, suivi() {}, toucher() {}, appui() {}, reseau() {}, montre() {} }
const options = new URLSearchParams(location.search)
const nuit = options.has('nuit')
// Au centre du combiné : pas de geste ni de bouton, et les couleurs du thème
const combine = /^[0-9a-f]{6}$/.exec(options.get('combine') ?? '')?.[0], fond = /^[0-9a-f]{6}$/.exec(options.get('fond') ?? '')?.[0] ?? '000000'
document.documentElement.classList.toggle('nuit', nuit)
setWorkerUrl(new URL('maplibre-gl-worker.mjs', location.href).href)

// ---- Pictogrammes, dessinés ici dans un carré de 24
const SIGNES = {
  ACCIDENT: ['#c62828', '#fff', c => { c.beginPath(); for (let i = 0; i < 16; i++) { const r = i % 2 ? 3.6 : 7.6, a = i * Math.PI / 8; c.lineTo(12 + r * Math.sin(a), 12 - r * Math.cos(a)) } c.closePath(); c.fill() }],
  OBSTACLE: ['#5d4037', '#fff', c => { c.beginPath(); c.moveTo(10.8, 5); c.lineTo(13.2, 5); c.lineTo(16.6, 16); c.lineTo(7.4, 16); c.closePath(); c.fill(); c.fillRect(5.5, 16.6, 13, 2.2); c.fillStyle = '#ff7043'; c.beginPath(); c.moveTo(9.6, 9); c.lineTo(14.4, 9); c.lineTo(15.2, 11.8); c.lineTo(8.8, 11.8); c.closePath(); c.fill() }],
  CLOSED: ['#d50000', '#fff', c => c.fillRect(5.5, 10, 13, 4)],
  WEATHER: ['#1565c0', '#fff', c => { c.lineWidth = 1.7; for (let i = 0; i < 6; i++) { c.save(); c.translate(12, 12); c.rotate(i * Math.PI / 3); c.beginPath(); c.moveTo(0, 0); c.lineTo(0, -7.2); c.moveTo(-2.2, -6.4); c.lineTo(0, -4.2); c.lineTo(2.2, -6.4); c.stroke(); c.restore() } }],
  WORKS: ['#ffb300', '#1a1a1a', c => { c.fillRect(7, 6, 1.6, 12.5); c.fillRect(15.4, 6, 1.6, 12.5); for (const y of [7.2, 12]) { c.fillRect(5, y, 14, 3.4); c.save(); c.beginPath(); c.rect(5.6, y + .6, 12.8, 2.2); c.clip(); c.strokeStyle = '#fff'; c.lineWidth = 1.7; for (let x = 4; x < 20; x += 3.8) { c.beginPath(); c.moveTo(x, y + 3.6); c.lineTo(x + 2.6, y); c.stroke() } c.restore() } }],
  REPORTED: ['#ff6d00', '#fff', c => { c.lineWidth = 2; c.beginPath(); c.moveTo(12, 5.2); c.lineTo(18.6, 17); c.lineTo(5.4, 17); c.closePath(); c.fill(); c.stroke(); c.fillStyle = '#c43e00'; c.fillRect(11, 8.6, 2, 4.8); c.beginPath(); c.arc(12, 15.4, 1.2, 0, 7); c.fill() }],
}
// Les plus graves passent devant et masquent les autres quand la place manque
const RANG = { ACCIDENT: 0, OBSTACLE: 1, CLOSED: 2, WEATHER: 3, WORKS: 4 }

function dessine(l, h, trace) {
  const e = document.createElement('canvas'); e.width = l * 3; e.height = h * 3
  const c = e.getContext('2d'); c.scale(3, 3); c.lineCap = c.lineJoin = 'round'; trace(c)
  return c.getImageData(0, 0, e.width, e.height)
}
const goutte = ([fond, trait, signe]) => dessine(48, 56, c => {
  c.shadowColor = 'rgba(0,0,0,.45)'; c.shadowBlur = 4; c.shadowOffsetY = 2; c.fillStyle = '#fff'
  c.beginPath(); c.arc(24, 23, 20, Math.PI * .72, Math.PI * .28); c.lineTo(24, 53); c.closePath(); c.fill()
  c.shadowColor = 'transparent'; c.fillStyle = fond; c.beginPath(); c.arc(24, 23, 17.3, 0, 7); c.fill()
  c.translate(24 - 17, 23 - 17); c.scale(17 / 12, 17 / 12); c.fillStyle = c.strokeStyle = trait; signe(c)
})
const fleche = dessine(52, 52, c => {
  c.shadowColor = 'rgba(0,0,0,.5)'; c.shadowBlur = 5; c.fillStyle = '#1e88ff'; c.strokeStyle = '#fff'; c.lineWidth = 4
  c.beginPath(); c.moveTo(26, 6); c.lineTo(42, 43); c.lineTo(26, 35); c.lineTo(10, 43); c.closePath(); c.stroke(); c.shadowColor = 'transparent'; c.fill()
})
const rond = dessine(28, 28, c => { c.shadowColor = 'rgba(0,0,0,.5)'; c.shadowBlur = 4; c.fillStyle = '#fff'; c.beginPath(); c.arc(14, 14, 10, 0, 7); c.fill(); c.shadowColor = 'transparent'; c.fillStyle = '#78909c'; c.beginPath(); c.arc(14, 14, 7, 0, 7); c.fill() })

// ---- Données
const vide = () => ({ type: 'FeatureCollection', features: [] })
const objet = (geometry, properties = {}) => ({ type: 'Feature', geometry, properties })
const point = (lat, lon, p) => objet({ type: 'Point', coordinates: [lon, lat] }, p)
const reste = { moi: vide(), dangers: vide(), signales: vide(), zones: vide() }
let charge = false
function donne(nom, d) { reste[nom] = d; if (charge) map.getSource(nom).setData(d) }

function cercle([lat, lon, r]) {
  const tour = []
  for (let i = 0; i <= 32; i++) { const a = i * Math.PI / 16; tour.push([+(lon + r * Math.sin(a) / (111195 * Math.cos(lat * Math.PI / 180))).toFixed(5), +(lat + r * Math.cos(a) / 111195).toFixed(5)]) }
  return objet({ type: 'Polygon', coordinates: [tour] })
}

// ---- Carte
const style = await (await fetch(nuit ? 'nuit.json' : 'jour.json')).json()
if (combine) {
  for (const e of [document.documentElement, document.body, document.getElementById('fond')]) e.style.background = '#' + fond
  const rvb = h => [0, 2, 4].map(i => parseInt(h.slice(i, i + 2), 16)), clair = rvb(combine), sombre = rvb(fond)
  const c = document.createElement('canvas').getContext('2d'), entre = (a, b, k) => a.map((x, i) => Math.round(x + (b[i] - x) * k))
  const mele = x => x < 1 ? entre(sombre, clair, Math.max(0, x)) : entre(clair, [255, 255, 255], Math.min(1, x - 1))
  /** Garde l'ordre des clartés, plus contrasté : du fond du thème à sa lumière, puis au blanc. */
  const teinte = s => {
    c.fillStyle = '#000'; c.fillStyle = s
    const n = c.fillStyle, [r, v, b, a = 1] = n[0] === '#' ? rvb(n.slice(1)) : n.match(/[\d.]+/g).map(Number)
    return `rgba(${mele(((.3 * r + .59 * v + .11 * b) / 255 - .25) * 2.4).join()},${a})`
  }
  const passe = o => typeof o === 'string' ? (/^(#|rgb|hsl)/.test(o) ? teinte(o) : o) : Array.isArray(o) ? o.map(passe) : o && typeof o === 'object' ? Object.fromEntries(Object.entries(o).map(([k, v]) => [k, passe(v)])) : o
  for (const l of style.layers) {
    l.paint = passe(l.paint ?? {})
    // Les grands axes ressortent
    const axe = /^highway_(major|motorway)_(inner|subtle)/.exec(l.id)?.[1]
    if (axe) l.paint['line-color'] = `rgb(${mele(axe === 'major' ? .65 : .95).join()})`
  }
}
const map = new Map({
  container: 'fond', style, center: [2.4, 46.6], zoom: 4.6, maxPitch: 60, dragRotate: false, interactive: !combine, attributionControl: combine ? false : { compact: true }, fadeDuration: 0,
  locale: { 'AttributionControl.ToggleAttribution': 'Sources de la carte', 'Map.Title': 'Carte' },
})

map.on('load', () => {
  for (const [nom, s] of Object.entries(SIGNES)) map.addImage(nom, goutte(s), { pixelRatio: 3 })
  map.addImage('fleche', fleche, { pixelRatio: 3 }); map.addImage('rond', rond, { pixelRatio: 3 })
  charge = true
  for (const nom of ['zones', 'dangers', 'signales', 'moi']) map.addSource(nom, { type: 'geojson', data: reste[nom] })
  // Sous les noms de lieux, qui restent lisibles
  const noms = map.getStyle().layers.find(l => l.type === 'symbol')?.id
  map.addLayer({ id: 'zones', type: 'fill', source: 'zones', minzoom: 8, paint: { 'fill-color': '#ffb300', 'fill-opacity': .22 } }, noms)
  map.addLayer({ id: 'zones-bord', type: 'line', source: 'zones', minzoom: 8, paint: { 'line-color': '#ff8f00', 'line-width': 2, 'line-opacity': .7 } }, noms)
  const signe = (id, seul) => map.addLayer({ id, type: 'symbol', source: id, layout: { 'icon-image': ['get', 'genre'], 'icon-anchor': 'bottom', 'icon-allow-overlap': seul, 'icon-ignore-placement': seul, 'symbol-sort-key': ['get', 'rang'], 'icon-size': ['interpolate', ['linear'], ['zoom'], 6, .6, 13, 1] } })
  signe('dangers', false); signe('signales', true)
  // Sur le combiné, la voiture est dessinée par l'application
  if (!combine) map.addLayer({ id: 'moi', type: 'symbol', source: 'moi', layout: { 'icon-image': ['get', 'image'], 'icon-rotate': ['get', 'cap'], 'icon-rotation-alignment': 'map', 'icon-pitch-alignment': 'map', 'icon-allow-overlap': true, 'icon-ignore-placement': true } })
  map.on('click', e => {
    const p = e.point, t = 12
    const vu = map.queryRenderedFeatures([[p.x - t, p.y - t], [p.x + t, p.y + t]], { layers: ['signales', 'dangers'] })[0]
    if (vu) pont.toucher(vu.properties.id)
  })
  pont.pret()
  // Le combiné garde sa route dessinée jusqu'à ce que le quartier soit là
  let vue = 0
  const guette = combine && setInterval(() => {
    if (!but || map.getZoom() < 11 || !map.queryRenderedFeatures().length) return
    // Un tour d'attente : juste après le saut, l'état est encore celui de l'ancienne vue
    if (!vue) { vue = Date.now(); return }
    if (map.areTilesLoaded() || Date.now() - vue > 4000) { clearInterval(guette); pont.montre() }
  }, 400)
})

// ---- Suivi de la voiture : une position par seconde, glissée entre les deux
let suivi = true, ici = null, but = null, depart = null, debut = 0, image = 0, montre = false
const tour = (a, b) => ((b - a + 540) % 360) - 180
function regler(s) { if (suivi === s) return; suivi = s; pont.suivi(s) }
function avance(t) {
  image = 0
  const k = Math.min(1, Math.max(0, (t - debut) / 1000)), m = (a, b) => a + (b - a) * k
  ici = { lat: m(depart.lat, but.lat), lon: m(depart.lon, but.lon), cap: depart.cap + tour(depart.cap, but.cap) * k, zoom: m(depart.zoom, but.zoom) }
  donne('moi', { type: 'FeatureCollection', features: [point(ici.lat, ici.lon, { cap: ici.cap, image: but.frais ? 'fleche' : 'rond' })] })
  if (suivi) cadre()
  if (k < 1) image = requestAnimationFrame(avance)
}
function cadre() { const suit = but.frais || combine; map.jumpTo({ center: [ici.lon, ici.lat], zoom: ici.zoom, bearing: suit ? ici.cap : 0, pitch: suit ? 45 : 0, padding: { top: suit ? map.getContainer().clientHeight * .35 : 0, bottom: 0, left: 0, right: 0 } }) }
for (const geste of ['dragstart', 'zoomstart', 'rotatestart', 'pitchstart']) map.on(geste, e => { if (e.originalEvent) regler(false) })
map.on('resize', () => { if (suivi && ici) cadre() })

// ---- Appui long : placer un danger
let appui = 0, dernier = 0
function long(e) { if (Date.now() - dernier < 1500) return; dernier = Date.now(); pont.appui(e.lngLat.lat, e.lngLat.wrap().lng) }
map.on('touchstart', e => { clearTimeout(appui); if (e.points.length === 1) appui = setTimeout(() => long(e), 650) })
for (const fin of ['touchmove', 'touchend', 'touchcancel', 'movestart']) map.on(fin, e => { if (fin !== 'movestart' || e.originalEvent) clearTimeout(appui) })
map.on('contextmenu', e => { clearTimeout(appui); long(e) })

// ---- Réseau coupé : les fonds manquants sont redemandés dès qu'il revient
let rate = 0, coupe = false
function reseau(ok) { if (coupe === !ok) return; coupe = !ok; pont.reseau(ok) }
map.on('error', e => { if (e.sourceId === 'openmaptiles' || /fetch|network|load/i.test(e.error?.message ?? '')) { rate = Date.now(); reseau(false) } })
map.on('sourcedata', e => { if (e.sourceId === 'openmaptiles' && e.tile && Date.now() - rate > 3000) reseau(true) })
setInterval(() => { if (coupe && Date.now() - rate > 9000) { rate = Date.now() - 4000; map.getSource('openmaptiles')?.setUrl(style.sources.openmaptiles.url) } }, 5000)

window.carte = {
  /** Position de la voiture ; frais : vrai pendant le trajet. */
  moi(lat, lon, cap, vitesse, frais) {
    but = { lat, lon, cap: cap ?? but?.cap ?? 0, zoom: !frais ? 13 : vitesse >= 90 ? 14 : vitesse >= 50 ? 15 : 16, frais }
    const loin = !ici || !frais || Math.abs(ici.lat - lat) + Math.abs(ici.lon - lon) > .02
    depart = loin ? { ...but } : { ...ici }; debut = performance.now()
    if (!image) image = requestAnimationFrame(avance)
  },
  /** [numéro, genre, latitude, longitude] pour chaque danger en cours. */
  dangers(liste) {
    const tous = liste.map(([id, genre, lat, lon]) => point(lat, lon, { id, genre, rang: RANG[genre] ?? 5 }))
    donne('dangers', { type: 'FeatureCollection', features: tous.filter(d => d.properties.genre !== 'REPORTED') })
    donne('signales', { type: 'FeatureCollection', features: tous.filter(d => d.properties.genre === 'REPORTED') })
  },
  /** [latitude, longitude, rayon] : déjà décalés et élargis par l'application. */
  zones(liste) { donne('zones', { type: 'FeatureCollection', features: liste.map(cercle) }) },
  recentrer() { regler(true); if (ici) cadre() },
  map,
}
