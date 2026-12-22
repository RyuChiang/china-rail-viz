async function requestJson(url) {
  const res = await fetch(url)
  if (!res.ok) {
    throw new Error(`请求失败 (${res.status})`)
  }
  return res.json()
}

function buildQuery(params = {}) {
  const search = new URLSearchParams()
  Object.entries(params).forEach(([k, v]) => {
    if (v !== undefined && v !== null && String(v).trim() !== '') {
      search.set(k, String(v).trim())
    }
  })
  const str = search.toString()
  return str ? `?${str}` : ''
}

export function fetchSystemInfo() {
  return requestJson('/api/system/info')
}

export function fetchMapNetwork() {
  return requestJson('/api/map/network')
}

export function searchTrains(params) {
  return requestJson(`/api/trains${buildQuery(params)}`)
}

export function fetchTrainDetail(trainNo) {
  return requestJson(`/api/trains/${encodeURIComponent(trainNo)}`)
}

export function searchStations(params) {
  return requestJson(`/api/stations${buildQuery(params)}`)
}

export function fetchStationDetail(stationId) {
  return requestJson(`/api/stations/${stationId}/detail`)
}

export function fetchOsmOverlay(level = 'trunk', bbox = null, includeUrban = false) {
  const params = { level }
  if (bbox) {
    params.minLon = bbox.minLon.toFixed(5)
    params.minLat = bbox.minLat.toFixed(5)
    params.maxLon = bbox.maxLon.toFixed(5)
    params.maxLat = bbox.maxLat.toFixed(5)
    if (level === 'detail') {
      params.includeUrban = includeUrban ? 'true' : 'false'
    }
  }
  return requestJson(`/api/map/osm-overlay${buildQuery(params)}`)
}

export function fetchOsmMeta() {
  return requestJson('/api/map/osm-meta')
}

export function suggestAnalysisStations(keyword = '', limit = 12) {
  return requestJson(`/api/analysis/stations/suggest${buildQuery({ keyword, limit })}`)
}

export function fetchTransferPlan(params) {
  return requestJson(`/api/analysis/transfer${buildQuery(params)}`)
}

export function fetchIsochroneAnalysis(params) {
  return requestJson(`/api/analysis/isochrone${buildQuery(params)}`)
}

export function fetchTopologyHubs(params = {}) {
  return requestJson(`/api/analysis/topology/hubs${buildQuery(params)}`)
}

export function fetchDisruptionSim(params) {
  return requestJson(`/api/analysis/topology/disrupt${buildQuery(params)}`)
}

export function fetchDashboardStats(refresh = false) {
  return requestJson(`/api/stats/dashboard${refresh ? '?refresh=true' : ''}`)
}

export function getStationsExportUrl(regionType = '') {
  return `/api/stats/export/stations${buildQuery({ regionType })}`
}

export function fetchPresetCorridors() {
  return requestJson('/api/engineering/corridors')
}

export function fetchMareyGraph(params) {
  return requestJson(`/api/engineering/marey${buildQuery(params)}`)
}

export function fetchTrainElevationProfile(trainNo) {
  return requestJson(`/api/engineering/profile/${encodeURIComponent(trainNo)}`)
}

export function fetchAiStatus() {
  return requestJson('/api/ai/status')
}

export async function sendAiChat(message) {
  const res = await fetch('/api/ai/chat', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ message })
  })
  if (!res.ok) {
    throw new Error(`请求失败 (${res.status})`)
  }
  return res.json()
}
