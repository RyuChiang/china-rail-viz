<template>
  <div class="map-wrapper">
    <div ref="mapContainer" class="map-canvas"></div>

    <!-- 未配置天地图 Key 时的优雅降级提示 -->
    <div v-if="backendOnline && !tiandituConfigured" class="key-warning">
      尚未检测到天地图 Key，请在 <code>backend/application-local.yml</code> 中配置
      <code>rail.map.tianditu-key</code> 后刷新页面。
    </div>

    <!-- 选中车次/站点/换乘/等时圈/拓扑/走廊时的顶部快捷清除条 -->
    <div
      v-if="selectedTrain || selectedStation || activeTransferPlan || activeIsochrone || activeTopology || activeCorridor"
      class="highlight-banner"
    >
      <span v-if="selectedTrain">
        正在高亮车次：<strong>{{ selectedTrain.trainNo }}</strong>
        （{{ selectedTrain.originStationName }} → {{ selectedTrain.destStationName }}，共
        {{ selectedTrain.stops?.length || 0 }} 站）
      </span>
      <span v-else-if="selectedStation">
        正在查看车站：<strong>{{ selectedStation.name }}（{{ getStationDisplaySystem(selectedStation) }}）</strong>
      </span>
      <span v-else-if="activeTransferPlan">
        换乘方案 {{ activeTransferPlan.plan?.rank }}：
        <strong>{{ activeTransferPlan.fromStation?.name }} → {{ activeTransferPlan.toStation?.name }}</strong>
        （{{ activeTransferPlan.plan?.transfers === 0 ? '直达' : `换乘 ${activeTransferPlan.plan?.transfers} 次` }}，
        总历时 {{ formatMinutes(activeTransferPlan.plan?.totalDurationMin) }}）
      </span>
      <span v-else-if="activeIsochrone">
        <template v-if="activeIsochrone.compareMode">
          双城等时圈对比：<strong>{{ activeIsochrone.originStation?.name }}</strong>（蓝）vs
          <strong>{{ activeIsochrone.compareStation?.name }}</strong>（橙）· {{ activeIsochrone.maxHours }}h 内共
          {{ activeIsochrone.totalStations }} 站
        </template>
        <template v-else>
          等时圈：<strong>{{ activeIsochrone.originStation?.name }}</strong>
          {{ activeIsochrone.maxHours }}h 内可达 {{ activeIsochrone.totalStations }} 站 / {{ activeIsochrone.totalCities }} 城
        </template>
      </span>
      <span v-else-if="activeTopology">
        <template v-if="activeTopology.mode === 'hubs'">
          路网枢纽拓扑评估：已标出 Top {{ activeTopology.hubs?.length || 0 }} 核心枢纽气泡
        </template>
        <template v-else-if="activeTopology.mode === 'disrupt'">
          中断仿真：封锁 <strong>{{ activeTopology.disruption?.blockedStation?.name }}</strong> ·
          波及 {{ activeTopology.disruption?.affectedTrainCount || 0 }} 趟车次
        </template>
      </span>
      <span v-else-if="activeCorridor">
        运行图走廊：<strong>{{ activeCorridor.fromStationName }} ↔ {{ activeCorridor.toStationName }}</strong>
        （{{ activeCorridor.summary?.totalKm }} km · 全天 {{ activeCorridor.summary?.totalTrains }} 趟 ·
        快车越行 {{ activeCorridor.summary?.overtakeCount }} 次）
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
          <label class="layer-item">
            <input type="checkbox" v-model="globalLayers.lineLabels" />
            <span class="layer-dot" style="background-color: #38bdf8"></span>
            <span>线路名称</span>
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
  getStationDisplaySystem
} from '../utils/railLabels'
import {
  createRailCanvasLayer,
  prepareGeoSegments,
  prepareSeedLines
} from '../utils/canvasRailLayer'
import { buildIsochronePolygon, getNorthAnchor } from '../utils/isochroneHull'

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
  activeTransferPlan: { type: Object, default: null },
  activeIsochrone: { type: Object, default: null },
  activeTopology: { type: Object, default: null },
  activeCorridor: { type: Object, default: null },
  hoverSample: { type: Object, default: null },
  focusTarget: { type: Object, default: null },
  sidebarCollapsed: { type: Boolean, default: false }
})

const emit = defineEmits(['station-click', 'clear-highlight', 'need-osm-detail'])

const mapContainer = ref(null)
let map = null
let activeBaseGroup = null
let railCanvasLayer = null
let highlightLayerGroup = null
let cursorLayerGroup = null
let focusPinGroup = null
let hoverTooltip = null
let lastDetailBounds = null
let lastDetailIncludeUrban = false
let pendingDetailBounds = null
let loadedDetailBounds = null
let detailTimer = null
let lastMouseMoveTs = 0

let compiledTrunk = []
let compiledDetail = []
let compiledSeedLines = []

const currentBase = ref('ter')
const zoomLevel = ref(4)
const cursorPos = reactive({ lon: '106.0000', lat: '34.5000' })

const baseModes = [
  { id: 'ter', label: '地形(无路网)', main: 'ter_w', anno: 'cta_w' },
  { id: 'vec', label: '矢量', main: 'vec_w', anno: 'cva_w' },
  { id: 'img', label: '影像', main: 'img_w', anno: 'cia_w' }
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
  osmOverlay: true,
  lineLabels: true
})

const regionalLayers = reactive(createRegionalLayerState())

function isRegionalModeVisible(regionType, mode) {
  const reg = regionType || 'MAINLAND'
  const grp = regionalLayers.find((g) => g.region === reg) || regionalLayers[0]
  if (!grp || !grp.enabled) return false
  const item = grp.items.find((i) =>
    Array.isArray(i.modes) ? i.modes.includes(mode) : i.mode === mode
  )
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

function hasUrbanLayerVisible() {
  return regionalLayers.some(
    (g) => g.enabled && g.items.some((i) => (i.mode === 'SUBWAY' || i.mode === 'LIGHT_RAIL') && i.visible)
  )
}

function requestDetailIfNeeded() {
  if (!map || zoomLevel.value < 9 || !props.osmMeta?.detailCount) return
  const curBounds = map.getBounds()
  const includeUrban = hasUrbanLayerVisible()
  if (
    lastDetailBounds &&
    lastDetailBounds.contains(curBounds) &&
    lastDetailIncludeUrban === includeUrban
  ) {
    return
  }

  clearTimeout(detailTimer)
  detailTimer = setTimeout(() => {
    if (!map || zoomLevel.value < 9) return
    const padded = map.getBounds().pad(0.35)
    const needUrban = hasUrbanLayerVisible()
    lastDetailBounds = padded
    lastDetailIncludeUrban = needUrban
    pendingDetailBounds = padded
    emit('need-osm-detail', {
      minLon: padded.getWest(),
      minLat: padded.getSouth(),
      maxLon: padded.getEast(),
      maxLat: padded.getNorth(),
      includeUrban: needUrban
    })
  }, 220)
}

function syncCanvasState() {
  if (!railCanvasLayer) return
  railCanvasLayer.setState({
    osmTrunk: compiledTrunk,
    osmDetail: compiledDetail,
    osmDetailBounds: loadedDetailBounds,
    osmMeta: props.osmMeta,
    seedLines: compiledSeedLines,
    stations: props.network?.stations || [],
    transferEdges: props.network?.transferEdges || [],
    hasHighlight: Boolean(
      props.selectedTrain ||
        props.selectedStation ||
        props.activeTransferPlan ||
        props.activeIsochrone ||
        props.activeTopology ||
        props.activeCorridor
    ),
    globalLayers: {
      hub: globalLayers.hub,
      osmOverlay: globalLayers.osmOverlay,
      lineLabels: globalLayers.lineLabels
    },
    isRegionalModeVisible
  })
}

function formatMinutes(min) {
  const m = Number(min || 0)
  const h = Math.floor(m / 60)
  const rem = m % 60
  return h > 0 ? `${h}h${rem}m` : `${rem}m`
}

function renderHighlight() {
  if (!map || !highlightLayerGroup) return
  highlightLayerGroup.clearLayers()

  // 1. 联合换乘方案分段贴轨高亮
  if (props.activeTransferPlan?.plan?.segments?.length) {
    const legColors = ['#38bdf8', '#f59e0b', '#10b981', '#a855f7']
    const allPts = []
    const segs = props.activeTransferPlan.plan.segments

    for (const seg of segs) {
      if (seg.kind === 'RIDE') {
        const color = legColors[(seg.legIndex || 0) % legColors.length]
        const latlngs =
          seg.routeCoords && seg.routeCoords.length >= 2
            ? seg.routeCoords.map(([lon, lat]) => [lat, lon])
            : [
                [seg.fromLat, seg.fromLon],
                [seg.toLat, seg.toLon]
              ]
        allPts.push(...latlngs)

        L.polyline(latlngs, { color: '#0f172a', weight: 7, opacity: 0.45 }).addTo(highlightLayerGroup)
        L.polyline(latlngs, { color, weight: 4, opacity: 1 })
          .bindTooltip(`${seg.trainNo}：${seg.fromStationName} → ${seg.toStationName}（${seg.departTime}-${seg.arriveTime}）`)
          .addTo(highlightLayerGroup)
      } else if (seg.kind === 'TRANSFER' && seg.fromStationId !== seg.toStationId) {
        const pts = [
          [seg.fromLat, seg.fromLon],
          [seg.toLat, seg.toLon]
        ]
        allPts.push(...pts)
        L.polyline(pts, { color: '#22c55e', weight: 3, dashArray: '6 6', opacity: 0.95 })
          .bindTooltip(`${seg.note}（候车约 ${formatMinutes(seg.waitMin)}）`)
          .addTo(highlightLayerGroup)
      }
    }

    const fromSt = props.activeTransferPlan.fromStation
    const toSt = props.activeTransferPlan.toStation
    for (const seg of segs) {
      if (seg.kind !== 'RIDE') continue
      const isStart = seg.fromStationId === fromSt?.id
      const isEnd = seg.toStationId === toSt?.id
      if (!isStart) {
        L.circleMarker([seg.fromLat, seg.fromLon], {
          radius: 6.5, color: '#0f172a', weight: 2, fillColor: '#22c55e', fillOpacity: 1
        })
          .bindTooltip(`换乘站：${seg.fromStationName}（乘 ${seg.trainNo}）`, { direction: 'top', permanent: true })
          .addTo(highlightLayerGroup)
      }
      if (!isEnd) {
        L.circleMarker([seg.toLat, seg.toLon], {
          radius: 5.5, color: '#0f172a', weight: 2, fillColor: '#fde047', fillOpacity: 1
        })
          .bindTooltip(`到达：${seg.toStationName}`, { direction: 'top' })
          .addTo(highlightLayerGroup)
      }
    }
    if (fromSt) {
      L.circleMarker([fromSt.lat, fromSt.lon], {
        radius: 8, color: '#ffffff', weight: 2.5, fillColor: '#10b981', fillOpacity: 1
      })
        .bindTooltip(`起点：${fromSt.name}`, { direction: 'top', permanent: true })
        .addTo(highlightLayerGroup)
    }
    if (toSt) {
      L.circleMarker([toSt.lat, toSt.lon], {
        radius: 8, color: '#ffffff', weight: 2.5, fillColor: '#ef4444', fillOpacity: 1
      })
        .bindTooltip(`终点：${toSt.name}`, { direction: 'top', permanent: true })
        .addTo(highlightLayerGroup)
    }

    if (allPts.length >= 2) {
      map.fitBounds(L.latLngBounds(allPts), {
        paddingTopLeft: [390, 65],
        paddingBottomRight: [270, 60],
        maxZoom: 9
      })
    }
    return
  }

  // 2. 等时圈可达性 / 双城对比分级渲染（含平滑范围面 + 站点）
  if (props.activeIsochrone?.originStation) {
    const tierColors = ['#10b981', '#38bdf8', '#f59e0b', '#f97316', '#a855f7']
    const tierThresholds = [
      { maxMin: 60, label: '1h 圈', color: '#10b981', pad: 0.14 },
      { maxMin: 120, label: '2h 圈', color: '#38bdf8', pad: 0.18 },
      { maxMin: 240, label: '4h 圈', color: '#f59e0b', pad: 0.24 },
      { maxMin: 360, label: '6h 圈', color: '#f97316', pad: 0.28 },
      { maxMin: 720, label: `${props.activeIsochrone.maxHours}h 圈`, color: '#a855f7', pad: 0.32 }
    ]
    const iso = props.activeIsochrone
    const list = iso.reachable || []
    const boundsPts = [[iso.originStation.lat, iso.originStation.lon]]
    if (iso.compareMode && iso.compareStation) {
      boundsPts.push([iso.compareStation.lat, iso.compareStation.lon])
    }

    // 2A. 绘制等时圈平滑范围多边形（由外向内叠加）
    if (iso.compareMode && iso.compareStation) {
      const ptsA = list.filter((s) => s.durationA != null)
      const ptsB = list.filter((s) => s.durationB != null)
      const polyA = buildIsochronePolygon(iso.originStation, ptsA, 0.25)
      const polyB = buildIsochronePolygon(iso.compareStation, ptsB, 0.25)
      if (polyA.length >= 3) {
        L.polygon(polyA, {
          color: '#38bdf8',
          weight: 2,
          dashArray: '6 4',
          fillColor: '#38bdf8',
          fillOpacity: 0.14,
          interactive: false
        }).addTo(highlightLayerGroup)
      }
      if (polyB.length >= 3) {
        L.polygon(polyB, {
          color: '#f97316',
          weight: 2,
          dashArray: '6 4',
          fillColor: '#f97316',
          fillOpacity: 0.14,
          interactive: false
        }).addTo(highlightLayerGroup)
      }
    } else {
      const maxMinLimit = (iso.maxHours || 6) * 60
      const activeRings = tierThresholds.filter(
        (t, idx) => t.maxMin <= maxMinLimit || (idx === tierThresholds.length - 1 && maxMinLimit > 360)
      )
      for (let i = activeRings.length - 1; i >= 0; i--) {
        const ringCfg = activeRings[i]
        const subset = list.filter((s) => s.durationMin <= ringCfg.maxMin)
        if (!subset.length) continue
        const poly = buildIsochronePolygon(iso.originStation, subset, ringCfg.pad)
        if (poly.length < 3) continue
        L.polygon(poly, {
          color: ringCfg.color,
          weight: 1.8,
          dashArray: i === activeRings.length - 1 ? '6 4' : undefined,
          fillColor: ringCfg.color,
          fillOpacity: 0.11,
          interactive: false
        }).addTo(highlightLayerGroup)

        const anchor = getNorthAnchor(poly)
        if (anchor) {
          L.marker(anchor, {
            interactive: false,
            icon: L.divIcon({
              className: 'iso-ring-label',
              html: `<span style="border-color:${ringCfg.color};color:${ringCfg.color}">${ringCfg.label}</span>`,
              iconSize: [52, 20],
              iconAnchor: [26, 10]
            })
          }).addTo(highlightLayerGroup)
        }
      }
    }

    // 2B. 绘制可达站点圆点
    for (const st of list) {
      let color = tierColors[st.tier] || '#94a3b8'
      let tip = `${st.name}（${st.city}）· 最快 ${formatMinutes(st.durationMin)} · ${
        st.transfers === 0 ? '直达' : `换乘${st.transfers}次`
      }`
      if (iso.compareMode) {
        if (st.winner === 'A_ONLY' || st.winner === 'A_FASTER') color = '#38bdf8'
        else if (st.winner === 'B_ONLY' || st.winner === 'B_FASTER') color = '#f97316'
        else color = '#a855f7'
        const aTxt = st.durationA == null ? '不可达' : formatMinutes(st.durationA)
        const bTxt = st.durationB == null ? '不可达' : formatMinutes(st.durationB)
        tip = `${st.name}（${st.city}）· ${iso.originStation.name} ${aTxt} / ${iso.compareStation.name} ${bTxt}`
      }

      L.circleMarker([st.lat, st.lon], {
        radius: st.durationMin <= 120 ? 5.5 : 4.2,
        color: '#0f172a',
        weight: 1.2,
        fillColor: color,
        fillOpacity: 0.9
      })
        .bindTooltip(tip, { direction: 'top' })
        .on('click', () => emit('station-click', st.stationId))
        .addTo(highlightLayerGroup)

      if (boundsPts.length < 400) {
        boundsPts.push([st.lat, st.lon])
      }
    }

    // 起点标识
    L.circleMarker([iso.originStation.lat, iso.originStation.lon], {
      radius: 9, color: '#ffffff', weight: 2.5, fillColor: iso.compareMode ? '#38bdf8' : '#ef4444', fillOpacity: 1
    })
      .bindTooltip(`出发站：${iso.originStation.name}`, { direction: 'top', permanent: true })
      .addTo(highlightLayerGroup)

    if (iso.compareMode && iso.compareStation) {
      L.circleMarker([iso.compareStation.lat, iso.compareStation.lon], {
        radius: 9, color: '#ffffff', weight: 2.5, fillColor: '#f97316', fillOpacity: 1
      })
        .bindTooltip(`对比站：${iso.compareStation.name}`, { direction: 'top', permanent: true })
        .addTo(highlightLayerGroup)
    }

    if (boundsPts.length >= 2) {
      map.fitBounds(L.latLngBounds(boundsPts), {
        paddingTopLeft: [390, 65],
        paddingBottomRight: [270, 60],
        maxZoom: 8
      })
    }
    return
  }

  // 3. 枢纽拓扑气泡 & 中断仿真绕行对比
  if (props.activeTopology) {
    if (props.activeTopology.mode === 'hubs' && props.activeTopology.hubs?.length) {
      const hubs = props.activeTopology.hubs
      const pts = []
      for (const h of hubs) {
        const radius = Math.max(7, Math.min(18, 6 + (h.score / 100) * 12))
        const color = h.rank <= 5 ? '#ef4444' : h.rank <= 12 ? '#f97316' : '#facc15'
        L.circleMarker([h.lat, h.lon], {
          radius,
          color: '#0f172a',
          weight: 1.8,
          fillColor: color,
          fillOpacity: 0.78
        })
          .bindTooltip(
            `#${h.rank} ${h.name}（综合 ${h.score}分 · 车次 ${h.trainCount} · 直达 ${h.degree}站 · 介数 ${h.betweenness}）`,
            { direction: 'top', permanent: h.rank <= 5 }
          )
          .on('click', () => emit('station-click', h.stationId))
          .addTo(highlightLayerGroup)
        pts.push([h.lat, h.lon])
      }
      if (pts.length >= 2) {
        map.fitBounds(L.latLngBounds(pts), {
          paddingTopLeft: [390, 65],
          paddingBottomRight: [270, 60],
          maxZoom: 7
        })
      }
      return
    }

    if (props.activeTopology.mode === 'disrupt' && props.activeTopology.disruption?.blockedStation) {
      const sim = props.activeTopology.disruption
      const blk = sim.blockedStation
      const pts = [[blk.lat, blk.lon]]

      if (sim.normalPath?.routeCoords?.length >= 2) {
        const normalPts = sim.normalPath.routeCoords.map(([lon, lat]) => [lat, lon])
        pts.push(...normalPts)
        L.polyline(normalPts, {
          color: '#22c55e',
          weight: 3.5,
          dashArray: '7 6',
          opacity: 0.85
        })
          .bindTooltip(`原最优路径（${formatMinutes(sim.normalPath.totalDurationMin)}）`)
          .addTo(highlightLayerGroup)
      }

      if (sim.detourPath?.routeCoords?.length >= 2) {
        const detourPts = sim.detourPath.routeCoords.map(([lon, lat]) => [lat, lon])
        pts.push(...detourPts)
        L.polyline(detourPts, { color: '#0f172a', weight: 6.5, opacity: 0.45 }).addTo(highlightLayerGroup)
        L.polyline(detourPts, {
          color: '#f59e0b',
          weight: 4,
          opacity: 1
        })
          .bindTooltip(`绕行替代路径（${formatMinutes(sim.detourPath.totalDurationMin)}）`)
          .addTo(highlightLayerGroup)
      }

      if (sim.fromStation) {
        L.circleMarker([sim.fromStation.lat, sim.fromStation.lon], {
          radius: 7.5, color: '#ffffff', weight: 2, fillColor: '#10b981', fillOpacity: 1
        })
          .bindTooltip(`起点：${sim.fromStation.name}`, { direction: 'top', permanent: true })
          .addTo(highlightLayerGroup)
      }
      if (sim.toStation) {
        L.circleMarker([sim.toStation.lat, sim.toStation.lon], {
          radius: 7.5, color: '#ffffff', weight: 2, fillColor: '#38bdf8', fillOpacity: 1
        })
          .bindTooltip(`终点：${sim.toStation.name}`, { direction: 'top', permanent: true })
          .addTo(highlightLayerGroup)
      }

      // 封锁枢纽醒目红叉/光晕
      L.circleMarker([blk.lat, blk.lon], {
        radius: 16, color: '#ef4444', weight: 2.5, fillColor: '#ef4444', fillOpacity: 0.25
      }).addTo(highlightLayerGroup)
      L.marker([blk.lat, blk.lon], {
        icon: L.divIcon({
          className: 'blocked-hub-icon',
          html: '<span>✕</span>',
          iconSize: [24, 24],
          iconAnchor: [12, 12]
        })
      })
        .bindTooltip(`已封锁：${blk.name}（波及 ${sim.affectedTrainCount} 趟车）`, { direction: 'top', permanent: true })
        .addTo(highlightLayerGroup)

      if (pts.length >= 2) {
        map.fitBounds(L.latLngBounds(pts), {
          paddingTopLeft: [390, 65],
          paddingBottomRight: [270, 60],
          maxZoom: 8
        })
      } else {
        map.flyTo([blk.lat, blk.lon], Math.max(map.getZoom(), 7), { duration: 0.7 })
      }
      return
    }
  }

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
    centerMarker.bindTooltip(`${st.name}（${getStationDisplaySystem(st)}）`, {
      permanent: true,
      direction: 'top'
    })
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
    return
  }

  // 6. 列车运行图走廊轴线高亮
  if (props.activeCorridor?.stations?.length >= 2) {
    const cSts = props.activeCorridor.stations
    const latlngs =
      props.activeCorridor.corridorCoords?.length >= 2
        ? props.activeCorridor.corridorCoords.map(([lon, lat]) => [lat, lon])
        : cSts.map((s) => [s.lat, s.lon])

    L.polyline(latlngs, { color: '#0f172a', weight: 7, opacity: 0.45 }).addTo(highlightLayerGroup)
    L.polyline(latlngs, { color: '#38bdf8', weight: 4, opacity: 0.95 }).addTo(highlightLayerGroup)

    cSts.forEach((s, idx) => {
      const isEnd = idx === 0 || idx === cSts.length - 1
      L.circleMarker([s.lat, s.lon], {
        radius: isEnd ? 7.5 : 4.8,
        color: '#0f172a',
        weight: 1.8,
        fillColor: isEnd ? '#ef4444' : '#38bdf8',
        fillOpacity: 1
      })
        .bindTooltip(`${s.name}（K${s.km} km）`, { direction: 'top', permanent: isEnd })
        .on('click', () => emit('station-click', s.stationId))
        .addTo(highlightLayerGroup)
    })

    map.fitBounds(L.latLngBounds(latlngs), {
      paddingTopLeft: [390, 60],
      paddingBottomRight: [270, 340],
      maxZoom: 8
    })
  }
}

function renderProfileCursor(sample) {
  if (!map || !cursorLayerGroup) return
  cursorLayerGroup.clearLayers()
  if (!sample || sample.lat == null || sample.lon == null) return

  const color = sample.type === 'TUNNEL' ? '#c084fc' : sample.type === 'BRIDGE' ? '#f59e0b' : '#38bdf8'
  const structTxt =
    sample.type === 'TUNNEL'
      ? ` · 隧道(${sample.name || '穿山段'})`
      : sample.type === 'BRIDGE'
        ? ` · 大桥(${sample.name || '高架段'})`
        : ''

  L.circleMarker([sample.lat, sample.lon], {
    radius: 13,
    color,
    weight: 2,
    fillColor: color,
    fillOpacity: 0.28,
    interactive: false
  }).addTo(cursorLayerGroup)

  L.circleMarker([sample.lat, sample.lon], {
    radius: 5.5,
    color: '#ffffff',
    weight: 2,
    fillColor: '#ef4444',
    fillOpacity: 1,
    interactive: false
  })
    .bindTooltip(`K${sample.km} km · 地表 ${sample.terrainM}m / 轨面 ${sample.trackM}m${structTxt}`, {
      permanent: true,
      direction: 'top',
      offset: [0, -8]
    })
    .addTo(cursorLayerGroup)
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

  railCanvasLayer = createRailCanvasLayer().addTo(map)
  highlightLayerGroup = L.layerGroup().addTo(map)
  cursorLayerGroup = L.layerGroup().addTo(map)
  focusPinGroup = L.layerGroup().addTo(map)
  hoverTooltip = L.tooltip({ direction: 'top', offset: [0, -6] })

  map.on('zoomend', () => {
    zoomLevel.value = map.getZoom()
    requestDetailIfNeeded()
  })

  map.on('moveend', () => {
    if (zoomLevel.value >= 9) {
      requestDetailIfNeeded()
    }
  })

  map.on('click', (e) => {
    const hit = railCanvasLayer?.findStationAt(e.containerPoint, 11)
    if (hit) {
      emit('station-click', hit.id)
    }
  })

  map.on('mousemove', (e) => {
    const now = performance.now()
    if (now - lastMouseMoveTs < 50) return
    lastMouseMoveTs = now

    cursorPos.lon = e.latlng.lng.toFixed(4)
    cursorPos.lat = e.latlng.lat.toFixed(4)

    const hit = railCanvasLayer?.findStationAt(e.containerPoint, 10)
    if (hit) {
      mapContainer.value.style.cursor = 'pointer'
      hoverTooltip
        .setLatLng([hit.lat, hit.lon])
        .setContent(`${hit.name}（${getStationDisplaySystem(hit)}）`)
      if (!map.hasLayer(hoverTooltip)) {
        hoverTooltip.addTo(map)
      }
      return
    }

    const lineHit = railCanvasLayer?.findLineAt(e.containerPoint, 7)
    mapContainer.value.style.cursor = ''
    if (lineHit) {
      hoverTooltip.setLatLng(e.latlng).setContent(lineHit.label)
      if (!map.hasLayer(hoverTooltip)) {
        hoverTooltip.addTo(map)
      }
    } else if (map.hasLayer(hoverTooltip)) {
      map.removeLayer(hoverTooltip)
    }
  })

  compiledTrunk = prepareGeoSegments(props.osmTrunk)
  compiledDetail = prepareGeoSegments(props.osmDetail)
  compiledSeedLines = prepareSeedLines(props.network?.lines)

  renderBaseLayer()
  syncCanvasState()
  requestDetailIfNeeded()
})

watch(
  () => props.tiandituKey,
  (newVal) => {
    if (newVal) renderBaseLayer()
  }
)

watch(
  () => props.osmTrunk,
  (val) => {
    compiledTrunk = prepareGeoSegments(val)
    syncCanvasState()
  }
)

watch(
  () => props.osmDetail,
  (val) => {
    compiledDetail = prepareGeoSegments(val)
    loadedDetailBounds = val ? pendingDetailBounds : null
    syncCanvasState()
  }
)

watch(
  () => [props.network, props.osmMeta],
  () => {
    compiledSeedLines = prepareSeedLines(props.network?.lines)
    syncCanvasState()
    requestDetailIfNeeded()
  }
)

watch(
  () => [regionalLayers, globalLayers],
  () => {
    syncCanvasState()
    requestDetailIfNeeded()
  },
  { deep: true }
)

watch(
  () => [
    props.selectedTrain,
    props.selectedStation,
    props.activeTransferPlan,
    props.activeIsochrone,
    props.activeTopology,
    props.activeCorridor
  ],
  () => {
    syncCanvasState()
    renderHighlight()
  }
)

watch(
  () => props.hoverSample,
  (s) => {
    renderProfileCursor(s)
  }
)

watch(
  () => props.focusTarget,
  (t) => {
    if (!map || !focusPinGroup) return
    focusPinGroup.clearLayers()
    if (!t || t.lat == null || t.lon == null) return

    map.flyTo([t.lat, t.lon], Math.max(map.getZoom(), 9), { duration: 0.6 })

    const color =
      t.type === 'TUNNEL' ? '#c084fc' : t.type === 'BRIDGE' ? '#f59e0b' : '#ef4444'
    const prefix =
      t.type === 'TUNNEL' ? '隧道 · ' : t.type === 'BRIDGE' ? '大桥 · ' : ''
    const title = t.label || (t.name ? `${prefix}${t.name}` : '定位点')
    const meta =
      t.startKm != null && t.endKm != null
        ? `（K${t.startKm}~K${t.endKm}${t.lengthKm != null ? ` · ${t.lengthKm}km` : ''}）`
        : ''

    L.circleMarker([t.lat, t.lon], {
      radius: 16,
      color,
      weight: 2.5,
      fillColor: color,
      fillOpacity: 0.22,
      interactive: false
    }).addTo(focusPinGroup)

    L.circleMarker([t.lat, t.lon], {
      radius: 6.5,
      color: '#ffffff',
      weight: 2.5,
      fillColor: '#ef4444',
      fillOpacity: 1,
      interactive: false
    })
      .bindTooltip(`${title}${meta}`, {
        permanent: true,
        direction: 'top',
        offset: [0, -10]
      })
      .addTo(focusPinGroup)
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
  background: #e2e8f0;
}

.map-canvas :deep(.leaflet-tile-pane) {
  filter: grayscale(100%) contrast(0.95) brightness(1.06);
}

.map-canvas :deep(.iso-ring-label) {
  background: transparent;
  border: none;
  pointer-events: none;
}

.map-canvas :deep(.iso-ring-label span) {
  display: inline-block;
  padding: 1px 6px;
  border-radius: 999px;
  border: 1px solid;
  background: rgba(15, 23, 42, 0.86);
  font-size: 11px;
  font-weight: 700;
  white-space: nowrap;
  box-shadow: 0 2px 6px rgba(0, 0, 0, 0.35);
}

.map-canvas :deep(.blocked-hub-icon) {
  background: transparent;
  border: none;
}

.map-canvas :deep(.blocked-hub-icon span) {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: 50%;
  background: #ef4444;
  color: #ffffff;
  font-size: 14px;
  font-weight: 800;
  border: 2px solid #ffffff;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.45);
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
  flex-wrap: wrap;
  justify-content: flex-start;
  gap: 6px 12px;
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
