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
      @clear-highlight="clearHighlight"
    />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import RailMap from './components/RailMap.vue'
import Sidebar from './components/Sidebar.vue'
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
const selectedTrain = ref(null)
const selectedStation = ref(null)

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

const network = reactive({
  lines: [],
  stations: [],
  transferEdges: []
})

const osmMeta = ref({ coveredRegions: [], trunkCount: 0, detailCount: 0 })
const osmTrunk = ref(null)
const osmDetail = ref(null)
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
    network.lines = net.lines || []
    network.stations = net.stations || []
    network.transferEdges = net.transferEdges || []
    osmMeta.value = meta
    osmTrunk.value = trunk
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
    const data = await fetchOsmOverlay('detail', bbox)
    if (seq === detailReqSeq) {
      osmDetail.value = data
    }
  } catch {
    // 保留现有缓存或 trunk 兜底
  }
}

async function handleSelectTrain(trainNo) {
  if (!trainNo) return
  try {
    const detail = await fetchTrainDetail(trainNo)
    selectedTrain.value = detail
    selectedStation.value = null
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
    selectedStation.value = detail
    selectedTrain.value = null
    activeSearchMode.value = 'station'
    sidebarCollapsed.value = false
  } catch (err) {
    console.error('获取站点详情失败:', err)
  }
}

function clearHighlight() {
  selectedTrain.value = null
  selectedStation.value = null
}

onMounted(() => {
  loadAll()
})
</script>
