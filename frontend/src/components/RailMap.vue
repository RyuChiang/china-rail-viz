<template>
  <div class="map-wrapper">
    <div ref="mapContainer" class="map-canvas"></div>

    <!-- 未配置天地图 Key 时的优雅降级提示 -->
    <div v-if="backendOnline && !tiandituConfigured" class="key-warning">
      尚未检测到天地图 Key，请在 <code>backend/application-local.yml</code> 中配置
      <code>rail.map.tianditu-key</code> 后刷新页面。
    </div>

    <!-- 选中车次/站点时的顶部快捷清除条 -->
    <div v-if="selectedTrain || selectedStation" class="highlight-banner">
      <span v-if="selectedTrain">
        正在高亮车次：<strong>{{ selectedTrain.trainNo }}</strong>
        （{{ selectedTrain.originStationName }} → {{ selectedTrain.destStationName }}，共
        {{ selectedTrain.stops?.length || 0 }} 站）
      </span>
      <span v-else-if="selectedStation">
        正在查看车站：<strong>{{ selectedStation.name }}（{{ getStationDisplaySystem(selectedStation) }}）</strong>
      </span>
      <button class="banner-clear-btn" @click="$emit('clear-highlight')">清除高亮</button>
    </div>

    <!-- 右上角浮层：底图切换 + 区域快捷定位 + 轨交图层控制 -->
    <div class="map-controls">
      <div class="control-card">
        <div class="control-title">天地图底图</div>
        <div class="btn-group">
          <button
            v-for="mode in baseModes"
            :key="mode.id"
            :class="['ctrl-btn', { active: currentBase === mode.id }]"
            @click="switchBaseLayer(mode.id)"
          >
            {{ mode.label }}
          </button>
        </div>
      </div>

      <div class="control-card">
        <div class="control-title">区域快捷定位</div>
        <div class="btn-group wrap">
          <button
            v-for="preset in regionPresets"
            :key="preset.id"
            class="ctrl-btn"
            @click="flyToRegion(preset)"
          >
            {{ preset.label }}
          </button>
        </div>
      </div>

      <div class="control-card layers-card">
        <div class="control-title">
          两岸四地轨交图层（{{ zoomLevel >= 7 ? '城市明细' : '全国干线' }}）
        </div>
        <div class="global-layer-row">
          <label class="layer-item">
            <input type="checkbox" v-model="globalLayers.hub" />
            <span class="layer-dot" style="background-color: #facc15"></span>
            <span>枢纽站点</span>
          </label>
          <label class="layer-item">
            <input type="checkbox" v-model="globalLayers.osmOverlay" />
            <span class="layer-dot" style="background-color: #94a3b8"></span>
            <span>OSM 真实底网</span>
          </label>
        </div>

        <div v-for="grp in regionalLayers" :key="grp.region" class="region-group">
          <label class="region-header">
            <input type="checkbox" v-model="grp.enabled" />
            <span>{{ grp.title }}</span>
          </label>
          <div class="layer-list" :class="{ disabled: !grp.enabled }">
            <label v-for="item in grp.items" :key="`${grp.region}-${item.mode}`" class="layer-item">
              <input type="checkbox" v-model="item.visible" :disabled="!grp.enabled" />
              <span class="layer-dot" :style="{ backgroundColor: item.color }"></span>
              <span>{{ item.label }}</span>
            </label>
          </div>
        </div>
      </div>
    </div>

    <!-- 左下角状态栏 -->
    <div class="status-bar" :class="{ shifted: !sidebarCollapsed }">
      <span>经度: {{ cursorPos.lon }}</span>
      <span>纬度: {{ cursorPos.lat }}</span>
      <span>缩放: Z{{ zoomLevel }}</span>
      <span class="divider">|</span>
      <span :class="backendOnline ? 'online-text' : 'offline-text'">
        后端: {{ backendOnline ? '已连接' : '未连接' }}
      </span>
      <span v-if="backendOnline">
        站点 {{ stats.stations }} · 线路 {{ stats.lines }} · 换乘 {{ stats.transferEdges }} · 车次 {{ stats.trains }}
      </span>
    </div>
  </div>
</template>

<script setup>
import { onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import L from 'leaflet'
import {
  createRegionalLayerState,
  getLocalizedModeLabel,
  getStationDisplaySystem,
  MODE_COLORS
} from '../utils/railLabels'

const props = defineProps({
  tiandituKey: { type: String, default: '' },
  tiandituConfigured: { type: Boolean, default: false },
  backendOnline: { type: Boolean, default: false },
  stats: {
    type: Object,
    default: () => ({ stations: 0, lines: 0, edges: 0, transferEdges: 0, trains: 0, trainStops: 0 })
  },
  network: {
    type: Object,
    default: () => ({ lines: [], stations: [], transferEdges: [] })
  },
  osmMeta: {
    type: Object,
    default: () => ({ coveredRegions: [], trunkCount: 0, detailCount: 0 })
  },
  osmTrunk: { type: Object, default: null },
  osmDetail: { type: Object, default: null },
  selectedTrain: { type: Object, default: null },
  selectedStation: { type: Object, default: null },
  sidebarCollapsed: { type: Boolean, default: false }
})

const emit = defineEmits(['station-click', 'clear-highlight', 'need-osm-detail'])

const mapContainer = ref(null)
let map = null
let activeBaseGroup = null
let osmOverlayGroup = null
let linesLayerGroup = null
let transferLayerGroup = null
let stationsLayerGroup = null
let highlightLayerGroup = null
let lastDetailBounds = null
let detailTimer = null

const currentBase = ref('vec')
const zoomLevel = ref(4)
const cursorPos = reactive({ lon: '106.0000', lat: '34.5000' })

const baseModes = [
  { id: 'vec', label: '矢量', main: 'vec_w', anno: 'cva_w' },
  { id: 'img', label: '影像', main: 'img_w', anno: 'cia_w' },
  { id: 'ter', label: '地形', main: 'ter_w', anno: 'cta_w' }
]

const regionPresets = [
  { id: 'china', label: '全国全图', center: [34.5, 106.0], zoom: 4 },
  { id: 'jjj', label: '京津冀', center: [39.6, 116.5], zoom: 8 },
  { id: 'yd', label: '长三角', center: [31.2, 120.2], zoom: 8 },
  { id: 'gba', label: '粤港澳大湾区', center: [22.55, 113.85], zoom: 10 },
  { id: 'tw', label: '台湾省', center: [23.7, 120.9], zoom: 8 }
]

const globalLayers = reactive({
  hub: true,
  osmOverlay: true
})

const regionalLayers = reactive(createRegionalLayerState())

function isRegionalModeVisible(regionType, mode) {
  const reg = regionType || 'MAINLAND'
  const grp = regionalLayers.find((g) => g.region === reg) || regionalLayers[0]
  if (!grp || !grp.enabled) return false
  const item = grp.items.find((i) => i.mode === mode)
  return item ? item.visible : true
}

function buildTiandituUrl(layerCode, key) {
  return `https://t{s}.tianditu.gov.cn/DataServer?T=${layerCode}&x={x}&y={y}&l={z}&tk=${key}`
}

function renderBaseLayer() {
  if (!map) return
  if (activeBaseGroup) {
    map.removeLayer(activeBaseGroup)
    activeBaseGroup = null
  }
  if (!props.tiandituKey) return

  const mode = baseModes.find((m) => m.id === currentBase.value) || baseModes[0]
  const subdomains = ['0', '1', '2', '3', '4', '5', '6', '7']
  const mainLayer = L.tileLayer(buildTiandituUrl(mode.main, props.tiandituKey), {
    subdomains,
    maxZoom: 18,
    minZoom: 3
  })
  const annoLayer = L.tileLayer(buildTiandituUrl(mode.anno, props.tiandituKey), {
    subdomains,
    maxZoom: 18,
    minZoom: 3
  })
  activeBaseGroup = L.layerGroup([mainLayer, annoLayer]).addTo(map)
}

function requestDetailIfNeeded() {
  if (!map || zoomLevel.value < 9 || !props.osmMeta?.detailCount) return
  const curBounds = map.getBounds()
  if (lastDetailBounds && lastDetailBounds.contains(curBounds)) return

  clearTimeout(detailTimer)
  detailTimer = setTimeout(() => {
    if (!map || zoomLevel.value < 9) return
    const padded = map.getBounds().pad(0.25)
    lastDetailBounds = padded
    emit('need-osm-detail', {
      minLon: padded.getWest(),
      minLat: padded.getSouth(),
      maxLon: padded.getEast(),
      maxLat: padded.getNorth()
    })
  }, 220)
}

function renderOsmOverlay() {
  if (!map || !osmOverlayGroup) return
  osmOverlayGroup.clearLayers()
  if (!globalLayers.osmOverlay) return

  const z = zoomLevel.value
  if (z >= 9) {
    requestDetailIfNeeded()
  }

  const activeGeo = z >= 9 && props.osmDetail?.features?.length ? props.osmDetail : props.osmTrunk
  const features = activeGeo?.features || []
  if (!features.length) return

  const filtered = features.filter((f) => {
    const mode = f?.properties?.mode || 'RAIL'
    const reg = f?.properties?.region || 'MAINLAND'
    if (!isRegionalModeVisible(reg, mode)) return false
    if ((mode === 'SUBWAY' || mode === 'LIGHT_RAIL') && z < 8) return false
    return true
  })

  if (!filtered.length) return

  const hasHighlight = Boolean(props.selectedTrain || props.selectedStation)
  L.geoJSON(
    { type: 'FeatureCollection', features: filtered },
    {
      style: (feature) => {
        const mode = feature?.properties?.mode || 'RAIL'
        const isTrunk = mode === 'HSR' || mode === 'RAIL'
        return {
          color: MODE_COLORS[mode] || '#94a3b8',
          weight: isTrunk ? (z >= 9 ? 2.6 : 1.8) : z >= 11 ? 2.2 : 1.4,
          opacity: hasHighlight ? 0.35 : 0.88
        }
      },
      onEachFeature: (feature, layer) => {
        const name = feature?.properties?.name
        const mode = feature?.properties?.mode
        const reg = feature?.properties?.region
        if (name) {
          layer.bindTooltip(`${name}（${getLocalizedModeLabel(mode, reg)}）`, { sticky: true })
        }
      }
    }
  ).addTo(osmOverlayGroup)
}

function renderNetwork() {
  if (!map || !linesLayerGroup || !transferLayerGroup || !stationsLayerGroup) return
  linesLayerGroup.clearLayers()
  transferLayerGroup.clearLayers()
  stationsLayerGroup.clearLayers()

  const z = zoomLevel.value
  const showUrbanDetail = z >= 7
  const hasHighlight = Boolean(props.selectedTrain || props.selectedStation)
  const baseOpacity = hasHighlight ? 0.32 : 0.86
  const osmCovered = new Set(globalLayers.osmOverlay ? props.osmMeta?.coveredRegions || [] : [])

  // 1. 绘制基准线路（若该区域已由 OSM 真实底网覆盖，则自动去重隐藏拟合线）
  for (const line of props.network.lines || []) {
    if (osmCovered.has(line.regionType)) continue
    if (!isRegionalModeVisible(line.regionType, line.transportMode)) continue
    if ((line.transportMode === 'SUBWAY' || line.transportMode === 'LIGHT_RAIL') && !showUrbanDetail) {
      continue
    }
    if (!line.geojson) continue
    try {
      const geo = JSON.parse(line.geojson)
      const coords = (geo.coordinates || []).map(([lon, lat]) => [lat, lon])
      if (coords.length < 2) continue
      const isTrunk = line.transportMode === 'HSR' || line.transportMode === 'RAIL'
      const poly = L.polyline(coords, {
        color: line.color || MODE_COLORS[line.transportMode] || '#38bdf8',
        weight: isTrunk ? (z >= 7 ? 3.5 : 2.4) : 2.2,
        opacity: baseOpacity,
        dashArray: line.transportMode === 'RAIL' ? '6 4' : null
      })
      poly.bindTooltip(
        `${line.name}（${getLocalizedModeLabel(line.transportMode, line.regionType)} · ${line.totalLengthKm} km）`,
        { sticky: true }
      )
      poly.addTo(linesLayerGroup)
    } catch {
      // 忽略无效 GeoJSON
    }
  }

  // 2. 城市放大层级显示跨制式换乘虚线
  if (showUrbanDetail) {
    for (const te of props.network.transferEdges || []) {
      const line = L.polyline(
        [
          [te.fromLat, te.fromLon],
          [te.toLat, te.toLon]
        ],
        {
          color: '#facc15',
          weight: 2,
          dashArray: '4 4',
          opacity: hasHighlight ? 0.35 : 0.85
        }
      )
      line.bindTooltip(`换乘接驳：${te.fromName} ↔ ${te.toName}（约 ${te.transferMin} 分钟）`, {
        sticky: true
      })
      line.addTo(transferLayerGroup)
    }
  }

  // 3. 分级 + 视口裁剪绘制站点
  const bounds = map.getBounds().pad(0.2)
  const hubEnabled = globalLayers.hub
  for (const st of props.network.stations || []) {
    if (!isRegionalModeVisible(st.regionType, st.transportMode)) continue

    const hubLvl = Number(st.hubLevel || 1)
    if (z < 7) {
      if (hubLvl < 4 || st.transportMode === 'SUBWAY' || st.transportMode === 'LIGHT_RAIL') continue
    } else if (z < 10) {
      if (hubLvl < 3 && st.transportMode !== 'HSR' && st.transportMode !== 'RAIL') continue
      if (!bounds.contains([st.lat, st.lon])) continue
    } else {
      if (!bounds.contains([st.lat, st.lon])) continue
    }

    if (!hubEnabled && Number(st.isHub) === 1 && st.transportMode !== 'SUBWAY') continue

    const isBigHub = hubLvl >= 5
    const marker = L.circleMarker([st.lat, st.lon], {
      radius: z >= 10 ? (isBigHub ? 6.5 : 4.2) : z >= 7 ? (isBigHub ? 5.5 : 3.8) : isBigHub ? 4.5 : 3,
      color: '#0f172a',
      weight: 1.2,
      fillColor: isBigHub ? '#facc15' : MODE_COLORS[st.transportMode] || '#38bdf8',
      fillOpacity: hasHighlight ? 0.45 : 0.92
    })
    marker.bindTooltip(`${st.name}（${getStationDisplaySystem(st)}）`, {
      direction: 'top',
      offset: [0, -4]
    })
    marker.on('click', () => {
      emit('station-click', st.id)
    })
    marker.addTo(stationsLayerGroup)
  }
}

function renderHighlight() {
  if (!map || !highlightLayerGroup) return
  highlightLayerGroup.clearLayers()

  if (props.selectedTrain && props.selectedTrain.stops?.length) {
    const stops = props.selectedTrain.stops
    const stopLatlngs = stops.map((s) => [s.lat, s.lon])
    const routeLatlngs =
      props.selectedTrain.routeCoords && props.selectedTrain.routeCoords.length >= 2
        ? props.selectedTrain.routeCoords.map(([lon, lat]) => [lat, lon])
        : stopLatlngs

    L.polyline(routeLatlngs, {
      color: '#38bdf8',
      weight: 6,
      opacity: 0.35
    }).addTo(highlightLayerGroup)

    L.polyline(routeLatlngs, {
      color: '#facc15',
      weight: 3.2,
      opacity: 1
    }).addTo(highlightLayerGroup)

    stops.forEach((s, idx) => {
      const isEndpoint = idx === 0 || idx === stops.length - 1
      const m = L.circleMarker([s.lat, s.lon], {
        radius: isEndpoint ? 7.5 : 5.5,
        color: '#0f172a',
        weight: 2,
        fillColor: isEndpoint ? '#ef4444' : '#facc15',
        fillOpacity: 1
      })
      m.bindTooltip(
        `${s.stopSeq}. ${s.stationName}（到 ${s.arriveTime} / 发 ${s.departTime}）`,
        { direction: 'top', permanent: isEndpoint }
      )
      m.on('click', () => emit('station-click', s.stationId))
      m.addTo(highlightLayerGroup)
    })

    const bounds = L.latLngBounds(routeLatlngs)
    map.fitBounds(bounds, {
      paddingTopLeft: [390, 60],
      paddingBottomRight: [270, 60],
      maxZoom: 9
    })
    return
  }

  if (props.selectedStation) {
    const st = props.selectedStation
    L.circleMarker([st.lat, st.lon], {
      radius: 13,
      color: '#38bdf8',
      weight: 2.5,
      fillColor: '#38bdf8',
      fillOpacity: 0.22
    }).addTo(highlightLayerGroup)

    const centerMarker = L.circleMarker([st.lat, st.lon], {
      radius: 6.5,
      color: '#ffffff',
      weight: 2,
      fillColor: '#ef4444',
      fillOpacity: 1
    })
    centerMarker.bindTooltip(`${st.name}（${st.city}）`, { permanent: true, direction: 'top' })
    centerMarker.addTo(highlightLayerGroup)

    for (const tr of st.transfers || []) {
      L.polyline(
        [
          [st.lat, st.lon],
          [tr.targetLat, tr.targetLon]
        ],
        {
          color: '#22c55e',
          weight: 2.8,
          dashArray: '5 5',
          opacity: 0.95
        }
      )
        .bindTooltip(`换乘 ${tr.targetStationName}（${tr.transferMin} 分钟）`)
        .addTo(highlightLayerGroup)

      L.circleMarker([tr.targetLat, tr.targetLon], {
        radius: 5.5,
        color: '#0f172a',
        weight: 1.5,
        fillColor: '#22c55e',
        fillOpacity: 1
      })
        .bindTooltip(`${tr.targetStationName}（点击跳转）`)
        .on('click', () => emit('station-click', tr.targetStationId))
        .addTo(highlightLayerGroup)
    }

    map.flyTo([st.lat, st.lon], Math.max(map.getZoom(), 9), { duration: 0.7 })
  }
}

function switchBaseLayer(modeId) {
  currentBase.value = modeId
  renderBaseLayer()
}

function flyToRegion(preset) {
  if (!map) return
  map.flyTo(preset.center, preset.zoom, { duration: 0.8 })
}

onMounted(() => {
  map = L.map(mapContainer.value, {
    preferCanvas: true,
    center: [34.5, 106.0],
    zoom: 4,
    minZoom: 3,
    maxZoom: 18,
    zoomControl: false,
    attributionControl: true
  })

  map.attributionControl.setPrefix('天地图合规底图 | 全国多制式轨交可视化系统')
  L.control.zoom({ position: 'bottomright' }).addTo(map)

  osmOverlayGroup = L.layerGroup().addTo(map)
  linesLayerGroup = L.layerGroup().addTo(map)
  transferLayerGroup = L.layerGroup().addTo(map)
  stationsLayerGroup = L.layerGroup().addTo(map)
  highlightLayerGroup = L.layerGroup().addTo(map)

  map.on('zoomend', () => {
    zoomLevel.value = map.getZoom()
    renderOsmOverlay()
    renderNetwork()
  })

  map.on('moveend', () => {
    if (zoomLevel.value >= 7) {
      renderOsmOverlay()
      renderNetwork()
    }
  })

  map.on('mousemove', (e) => {
    cursorPos.lon = e.latlng.lng.toFixed(4)
    cursorPos.lat = e.latlng.lat.toFixed(4)
  })

  renderBaseLayer()
  renderOsmOverlay()
  renderNetwork()
})

watch(
  () => [props.osmTrunk, props.osmDetail, props.osmMeta, regionalLayers, globalLayers],
  () => {
    renderOsmOverlay()
    renderNetwork()
  },
  { deep: true }
)

watch(
  () => props.tiandituKey,
  (newVal) => {
    if (newVal) renderBaseLayer()
  }
)

watch(
  () => [props.network.lines, props.network.stations, regionalLayers, globalLayers],
  () => {
    renderNetwork()
  },
  { deep: true }
)

watch(
  () => [props.selectedTrain, props.selectedStation],
  () => {
    renderNetwork()
    renderHighlight()
  }
)

onBeforeUnmount(() => {
  clearTimeout(detailTimer)
  if (map) {
    map.remove()
    map = null
  }
})
</script>

<style scoped>
.map-wrapper {
  position: relative;
  width: 100%;
  height: 100%;
}

.map-canvas {
  width: 100%;
  height: 100%;
}

.key-warning {
  position: absolute;
  top: 16px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 1000;
  background: rgba(245, 158, 11, 0.92);
  color: #0f172a;
  padding: 8px 14px;
  border-radius: 8px;
  font-size: 13px;
  font-weight: 500;
  box-shadow: 0 6px 20px rgba(0, 0, 0, 0.35);
}

.highlight-banner {
  position: absolute;
  top: 16px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 960;
  display: flex;
  align-items: center;
  gap: 12px;
  background: var(--bg-panel);
  border: 1px solid var(--accent);
  border-radius: 10px;
  padding: 8px 14px;
  font-size: 13px;
  color: var(--text-primary);
  backdrop-filter: blur(10px);
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.35);
}

.banner-clear-btn {
  border: 1px solid var(--border-color);
  background: rgba(239, 68, 68, 0.2);
  color: #fca5a5;
  font-size: 12px;
  padding: 3px 10px;
  border-radius: 6px;
  cursor: pointer;
}

.banner-clear-btn:hover {
  background: rgba(239, 68, 68, 0.35);
}

.map-controls {
  position: absolute;
  top: 16px;
  right: 16px;
  z-index: 900;
  width: 248px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.control-card {
  background: var(--bg-panel);
  border: 1px solid var(--border-color);
  border-radius: 10px;
  padding: 10px 12px;
  backdrop-filter: blur(10px);
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.3);
}

.control-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--text-secondary);
  margin-bottom: 8px;
}

.btn-group {
  display: flex;
  gap: 6px;
}

.btn-group.wrap {
  flex-wrap: wrap;
}

.ctrl-btn {
  border: 1px solid var(--border-color);
  background: var(--bg-card);
  color: var(--text-primary);
  font-size: 12px;
  padding: 5px 9px;
  border-radius: 6px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.ctrl-btn:hover {
  border-color: var(--accent);
}

.ctrl-btn.active {
  background: var(--accent);
  border-color: var(--accent);
  color: #0f172a;
  font-weight: 600;
}

.layers-card {
  max-height: 430px;
  overflow-y: auto;
}

.global-layer-row {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 6px;
  margin-bottom: 6px;
  border-bottom: 1px solid var(--border-color);
}

.region-group {
  margin-top: 6px;
  padding-top: 6px;
  border-top: 1px dashed rgba(148, 163, 184, 0.16);
}

.region-group:first-of-type {
  margin-top: 2px;
  padding-top: 2px;
  border-top: none;
}

.region-header {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--accent);
  cursor: pointer;
  margin-bottom: 4px;
}

.layer-list {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 4px 8px;
  padding-left: 4px;
}

.layer-list.disabled {
  opacity: 0.4;
}

.layer-item {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  cursor: pointer;
  color: var(--text-primary);
}

.layer-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
}

.status-bar {
  position: absolute;
  bottom: 14px;
  left: 16px;
  z-index: 900;
  display: flex;
  align-items: center;
  gap: 10px;
  background: var(--bg-panel);
  border: 1px solid var(--border-color);
  border-radius: 8px;
  padding: 6px 12px;
  font-size: 12px;
  color: var(--text-secondary);
  backdrop-filter: blur(10px);
  transition: left 0.2s ease;
}

.status-bar.shifted {
  left: 380px;
}

.divider {
  opacity: 0.4;
}

.online-text {
  color: var(--success);
  font-weight: 600;
}

.offline-text {
  color: var(--danger);
  font-weight: 600;
}
</style>
