<template>
  <div class="dash-panel">
    <div class="stats-grid">
      <div class="stat-item">
        <span class="stat-num">{{ stats.stations }}</span>
        <span class="stat-label">站点总数</span>
      </div>
      <div class="stat-item">
        <span class="stat-num">{{ stats.trains }}</span>
        <span class="stat-label">车次总数</span>
      </div>
      <div class="stat-item">
        <span class="stat-num">{{ stats.trainStops }}</span>
        <span class="stat-label">经停记录</span>
      </div>
      <div class="stat-item">
        <span class="stat-num">{{ stats.transferEdges }}</span>
        <span class="stat-label">近邻换乘</span>
      </div>
    </div>

    <div class="export-card">
      <div class="card-title">基础站点数据导出（CSV）</div>
      <div class="export-row">
        <select v-model="exportRegion" class="region-select">
          <option value="">全部区域（含大陆/港澳台/老挝）</option>
          <option value="MAINLAND">中国大陆</option>
          <option value="HK">中国香港</option>
          <option value="MO">中国澳门</option>
          <option value="TW">中国台湾</option>
          <option value="LA">老挝</option>
        </select>
        <a :href="exportUrl" class="export-btn" download>导出 CSV</a>
      </div>
    </div>

    <div v-if="loading" class="empty-tip">正在加载路网统计看板...</div>

    <div class="chart-card">
      <div class="card-title">最繁忙车站 Top10（按经停车次）</div>
      <div ref="busyChartEl" class="chart-box tall"></div>
    </div>

    <div class="chart-card">
      <div class="card-title">车次制式结构分布</div>
      <div ref="typeChartEl" class="chart-box"></div>
    </div>

    <div class="chart-card">
      <div class="card-title">各制式轨道与桥隧里程（km）</div>
      <div ref="modeChartEl" class="chart-box"></div>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import * as echarts from 'echarts'
import { fetchDashboardStats, getStationsExportUrl } from '../api/railApi'

defineProps({
  stats: {
    type: Object,
    default: () => ({ stations: 0, lines: 0, edges: 0, transferEdges: 0, trains: 0, trainStops: 0 })
  }
})

const loading = ref(false)
const exportRegion = ref('')
const exportUrl = computed(() => getStationsExportUrl(exportRegion.value))

const busyChartEl = ref(null)
const typeChartEl = ref(null)
const modeChartEl = ref(null)

let busyChart = null
let typeChart = null
let modeChart = null

const TYPE_LABEL = {
  G: 'G高铁',
  D: 'D动车',
  C: 'C城际',
  S: 'S市域',
  Z: 'Z直达',
  N: 'N特快',
  V: 'V快速/普客',
  Y: 'Y旅游',
  TRA: '台铁',
  THSR: '台湾高铁'
}

const MODE_LABEL = {
  HSR: '高铁',
  RAIL: '普速铁路',
  SUBWAY: '地铁/捷运',
  INTERCITY: '城际',
  LIGHT_RAIL: '轻轨',
  FOREST_RAIL: '林铁/观光'
}

function disposeCharts() {
  busyChart?.dispose()
  typeChart?.dispose()
  modeChart?.dispose()
  busyChart = null
  typeChart = null
  modeChart = null
}

function renderCharts(data) {
  disposeCharts()

  // 1. 最繁忙车站 Top10
  if (busyChartEl.value) {
    busyChart = echarts.init(busyChartEl.value)
    const top10 = (data.busyStations || []).slice(0, 10).reverse()
    busyChart.setOption({
      backgroundColor: 'transparent',
      tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' } },
      grid: { left: 74, right: 20, top: 8, bottom: 20 },
      xAxis: {
        type: 'value',
        axisLabel: { color: '#94a3b8', fontSize: 10 },
        splitLine: { lineStyle: { color: 'rgba(148,163,184,0.12)' } }
      },
      yAxis: {
        type: 'category',
        data: top10.map((s) => s.name),
        axisLabel: { color: '#e2e8f0', fontSize: 10 }
      },
      series: [
        {
          name: '经停车次',
          type: 'bar',
          data: top10.map((s) => s.trainCount),
          itemStyle: { color: '#38bdf8', borderRadius: [0, 4, 4, 0] },
          barMaxWidth: 14
        }
      ]
    })
  }

  // 2. 车次类型环形图
  if (typeChartEl.value) {
    typeChart = echarts.init(typeChartEl.value)
    const pieData = (data.trainTypes || []).map((t) => ({
      name: TYPE_LABEL[t.trainType] || t.trainType,
      value: t.cnt
    }))
    typeChart.setOption({
      backgroundColor: 'transparent',
      tooltip: { trigger: 'item', formatter: '{b}: {c} 趟 ({d}%)' },
      legend: {
        type: 'scroll',
        bottom: 0,
        textStyle: { color: '#94a3b8', fontSize: 10 },
        itemWidth: 10,
        itemHeight: 8
      },
      series: [
        {
          type: 'pie',
          radius: ['42%', '68%'],
          center: ['50%', '43%'],
          label: { show: false },
          data: pieData
        }
      ]
    })
  }

  // 3. 各制式轨道与桥隧里程
  if (modeChartEl.value) {
    modeChart = echarts.init(modeChartEl.value)
    const rows = (data.modeLengths || []).slice(0, 5)
    modeChart.setOption({
      backgroundColor: 'transparent',
      tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' } },
      legend: {
        top: 0,
        textStyle: { color: '#94a3b8', fontSize: 10 },
        itemWidth: 10,
        itemHeight: 8
      },
      grid: { left: 46, right: 12, top: 26, bottom: 24 },
      xAxis: {
        type: 'category',
        data: rows.map((r) => MODE_LABEL[r.mode] || r.mode),
        axisLabel: { color: '#e2e8f0', fontSize: 10 }
      },
      yAxis: {
        type: 'value',
        axisLabel: { color: '#94a3b8', fontSize: 10 },
        splitLine: { lineStyle: { color: 'rgba(148,163,184,0.12)' } }
      },
      series: [
        {
          name: '总里程',
          type: 'bar',
          data: rows.map((r) => r.totalKm),
          itemStyle: { color: '#38bdf8' },
          barMaxWidth: 16
        },
        {
          name: '桥梁',
          type: 'bar',
          data: rows.map((r) => r.bridgeKm),
          itemStyle: { color: '#f59e0b' },
          barMaxWidth: 16
        },
        {
          name: '隧道',
          type: 'bar',
          data: rows.map((r) => r.tunnelKm),
          itemStyle: { color: '#a855f7' },
          barMaxWidth: 16
        }
      ]
    })
  }
}

async function loadDashboard() {
  loading.value = true
  try {
    const data = await fetchDashboardStats(false)
    await nextTick()
    renderCharts(data)
  } catch {
    // 静默兜底
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  loadDashboard()
})

onBeforeUnmount(() => {
  disposeCharts()
})
</script>

<style scoped>
.dash-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.stats-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 7px;
}

.stat-item {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 8px;
  padding: 8px 10px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.stat-num {
  font-size: 16px;
  font-weight: 700;
  color: var(--accent);
}

.stat-label {
  font-size: 11px;
  color: var(--text-secondary);
}

.export-card,
.chart-card {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 9px;
  padding: 9px 10px;
}

.card-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--text-primary);
  margin-bottom: 7px;
}

.export-row {
  display: flex;
  gap: 6px;
}

.region-select {
  flex: 1;
  min-width: 0;
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.75);
  color: var(--text-primary);
  border-radius: 6px;
  padding: 5px 8px;
  font-size: 12px;
}

.export-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: var(--accent);
  color: #0f172a;
  font-weight: 700;
  font-size: 12px;
  padding: 0 12px;
  border-radius: 6px;
  text-decoration: none;
  white-space: nowrap;
}

.chart-box {
  width: 100%;
  height: 175px;
}

.chart-box.tall {
  height: 220px;
}

.empty-tip {
  text-align: center;
  font-size: 12px;
  color: var(--text-secondary);
}
</style>
