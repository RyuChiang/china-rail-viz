<template>
  <div class="app-layout">
    <RailMap
      :tianditu-key="systemInfo.tiandituKey"
      :tianditu-configured="systemInfo.tiandituConfigured"
      :backend-online="backendOnline"
      :stats="systemInfo.stats"
      :network="network"
      :osm-meta="osmMeta"
      :osm-trunk="osmTrunk"
      :osm-detail="osmDetail"
      :selected-train="selectedTrain"
      :selected-station="selectedStation"
      :active-transfer-plan="activeTransferPlan"
      :active-isochrone="activeIsochrone"
      :active-topology="activeTopology"
      :active-corridor="activeCorridor"
      :hover-sample="hoverProfileSample"
      :focus-target="focusTarget"
      :sidebar-collapsed="sidebarCollapsed"
      @station-click="handleSelectStation"
      @clear-highlight="clearHighlight"
      @need-osm-detail="loadOsmDetail"
    />
    <Sidebar
      :collapsed="sidebarCollapsed"
      :backend-online="backendOnline"
      :system-info="systemInfo"
      :selected-train="selectedTrain"
      :selected-station="selectedStation"
      :active-search-mode="activeSearchMode"
      @update:active-search-mode="activeSearchMode = $event"
      @toggle-collapse="sidebarCollapsed = !sidebarCollapsed"
      @refresh-status="loadAll"
      @select-train="handleSelectTrain"
      @select-station="handleSelectStation"
      @select-transfer-plan="handleSelectTransferPlan"
      @update-isochrone="handleUpdateIsochrone"
      @update-topology="handleUpdateTopology"
      @update-marey="handleUpdateMarey"
      @update-profile="handleUpdateProfile"
      @focus-point="handleFocusPoint"
      @clear-highlight="clearHighlight"
    />
    <EngineeringDock
      :marey-data="mareyData"
      :profile-data="profileData"
      :focus-target="focusTarget"
      :active-view="dockView"
      :open="dockOpen"
      :sidebar-collapsed="sidebarCollapsed"
      @update:active-view="dockView = $event"
      @close="dockOpen = false"
      @select-train="handleSelectTrain"
      @focus-point="handleFocusPoint"
      @hover-sample="hoverProfileSample = $event"
    />
    <AiAssistantWidget @ai-action="handleAiAction" />
  </div>
</template>

<script setup>
import { markRaw, onMounted, reactive, ref, shallowRef } from 'vue'
import RailMap from './components/RailMap.vue'
import Sidebar from './components/Sidebar.vue'
import EngineeringDock from './components/EngineeringDock.vue'
import AiAssistantWidget from './components/AiAssistantWidget.vue'
import {
  fetchMapNetwork,
  fetchOsmMeta,
  fetchOsmOverlay,
  fetchStationDetail,
  fetchSystemInfo,
  fetchTrainDetail
} from './api/railApi'

const sidebarCollapsed = ref(false)
const backendOnline = ref(false)
const activeSearchMode = ref('train')
const selectedTrain = shallowRef(null)
const selectedStation = shallowRef(null)
const activeTransferPlan = shallowRef(null)
const activeIsochrone = shallowRef(null)
const activeTopology = shallowRef(null)
const activeCorridor = shallowRef(null)
const mareyData = shallowRef(null)
const profileData = shallowRef(null)
const dockView = ref('marey')
const dockOpen = ref(false)
const hoverProfileSample = shallowRef(null)
const focusTarget = shallowRef(null)

const systemInfo = reactive({
  appName: '全国多制式轨道交通融合路网分析与可视化系统',
  version: 'V1.0',
  status: 'CONNECTING',
  database: 'SQLite',
  tiandituConfigured: false,
  tiandituKey: '',
  stats: {
    stations: 0,
    lines: 0,
    edges: 0,
    transferEdges: 0,
    trains: 0,
    trainStops: 0
  }
})

// 使用 shallowRef + markRaw，避免 Vue 对 1.8 万个站点和数十万个坐标点做深度响应式代理
const network = shallowRef(markRaw({ lines: [], stations: [], transferEdges: [] }))
const osmMeta = shallowRef(markRaw({ coveredRegions: [], trunkCount: 0, detailCount: 0 }))
const osmTrunk = shallowRef(null)
const osmDetail = shallowRef(null)
let detailReqSeq = 0

async function loadAll() {
  try {
    const [sys, net, meta, trunk] = await Promise.all([
      fetchSystemInfo(),
      fetchMapNetwork(),
      fetchOsmMeta().catch(() => ({ coveredRegions: [], trunkCount: 0, detailCount: 0 })),
      fetchOsmOverlay('trunk').catch(() => null)
    ])
    Object.assign(systemInfo, sys)
    network.value = markRaw({
      lines: net.lines || [],
      stations: net.stations || [],
      transferEdges: net.transferEdges || []
    })
    osmMeta.value = markRaw(meta)
    osmTrunk.value = trunk ? markRaw(trunk) : null
    backendOnline.value = true
  } catch {
    backendOnline.value = false
    systemInfo.status = 'OFFLINE'
  }
}

async function loadOsmDetail(bbox) {
  if (!bbox || !osmMeta.value?.detailCount) return
  const seq = ++detailReqSeq
  try {
    const data = await fetchOsmOverlay('detail', bbox, Boolean(bbox.includeUrban))
    if (seq === detailReqSeq) {
      osmDetail.value = data ? markRaw(data) : null
    }
  } catch {
    // 保留现有缓存或 trunk 兜底
  }
}

async function handleSelectTrain(trainNo) {
  if (!trainNo) return
  try {
    const detail = await fetchTrainDetail(trainNo)
    selectedTrain.value = detail ? markRaw(detail) : null
    selectedStation.value = null
    activeTransferPlan.value = null
    activeIsochrone.value = null
    activeTopology.value = null
    activeSearchMode.value = 'train'
    sidebarCollapsed.value = false
  } catch (err) {
    console.error('获取车次详情失败:', err)
  }
}

async function handleSelectStation(stationId) {
  if (!stationId) return
  try {
    const detail = await fetchStationDetail(stationId)
    selectedStation.value = detail ? markRaw(detail) : null
    selectedTrain.value = null
    activeTransferPlan.value = null
    activeIsochrone.value = null
    activeTopology.value = null
    activeSearchMode.value = 'station'
    sidebarCollapsed.value = false
  } catch (err) {
    console.error('获取站点详情失败:', err)
  }
}

function handleSelectTransferPlan(payload) {
  selectedTrain.value = null
  selectedStation.value = null
  activeIsochrone.value = null
  activeTopology.value = null
  activeTransferPlan.value = payload ? markRaw(payload) : null
}

function handleUpdateIsochrone(payload) {
  selectedTrain.value = null
  selectedStation.value = null
  activeTransferPlan.value = null
  activeTopology.value = null
  activeIsochrone.value = payload ? markRaw(payload) : null
}

function handleUpdateTopology(payload) {
  selectedTrain.value = null
  selectedStation.value = null
  activeTransferPlan.value = null
  activeIsochrone.value = null
  activeCorridor.value = null
  activeTopology.value = payload ? markRaw(payload) : null
}

function handleUpdateMarey(payload) {
  if (!payload) return
  const raw = markRaw(payload)
  mareyData.value = raw
  dockView.value = 'marey'
  dockOpen.value = true
  selectedTrain.value = null
  selectedStation.value = null
  activeTransferPlan.value = null
  activeIsochrone.value = null
  activeTopology.value = null
  activeCorridor.value = raw
}

async function handleUpdateProfile(payload) {
  if (!payload) return
  const raw = markRaw(payload)
  profileData.value = raw
  dockView.value = 'profile'
  dockOpen.value = true
  activeCorridor.value = null
  if (!selectedTrain.value || selectedTrain.value.trainNo !== raw.trainNo) {
    await handleSelectTrain(raw.trainNo)
  }
}

function handleFocusPoint(pt) {
  if (!pt || pt.lat == null || pt.lon == null) return
  focusTarget.value = { ...pt, lat: pt.lat, lon: pt.lon, ts: Date.now() }
}

async function handleAiAction(action) {
  if (!action || !action.type) return
  if (action.type === 'TRAIN' && action.trainNo) {
    await handleSelectTrain(action.trainNo)
  } else if (action.type === 'PROFILE' && action.payload) {
    await handleUpdateProfile(action.payload)
  } else if (action.type === 'MAREY' && action.payload) {
    handleUpdateMarey(action.payload)
  } else if (action.type === 'TRANSFER' && action.payload) {
    handleSelectTransferPlan(action.payload)
  } else if (action.type === 'ISOCHRONE' && action.payload) {
    handleUpdateIsochrone(action.payload)
  } else if ((action.type === 'HUBS' || action.type === 'DISRUPT') && action.payload) {
    handleUpdateTopology(action.payload)
  }
}

function clearHighlight() {
  selectedTrain.value = null
  selectedStation.value = null
  activeTransferPlan.value = null
  activeIsochrone.value = null
  activeTopology.value = null
  activeCorridor.value = null
  hoverProfileSample.value = null
}

onMounted(() => {
  loadAll()
})
</script>
