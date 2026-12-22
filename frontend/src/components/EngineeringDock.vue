<template>
  <div
    v-if="visible"
    class="eng-dock"
    :class="{ shifted: !sidebarCollapsed, expanded }"
    @mouseleave="$emit('hover-sample', null)"
  >
    <header class="dock-header">
      <div class="dock-tabs">
        <button
          v-if="mareyData"
          :class="['dock-tab', { active: activeView === 'marey' }]"
          @click="$emit('update:active-view', 'marey')"
        >
          列车运行图 · {{ mareyData.fromStationName }}↔{{ mareyData.toStationName }}
        </button>
        <button
          v-if="profileData"
          :class="['dock-tab', { active: activeView === 'profile' }]"
          @click="$emit('update:active-view', 'profile')"
        >
          海拔桥隧纵剖面 · {{ profileData.trainNo }}（桥隧比 {{ profileData.stats?.bridgeTunnelRatio }}%）
        </button>
      </div>

      <div class="dock-legend" v-if="activeView === 'marey'">
        <span><i class="lg g"></i>G高铁</span>
        <span><i class="lg d"></i>D动车</span>
        <span><i class="lg c"></i>C/S城际</span>
        <span><i class="lg p"></i>普速/台铁</span>
        <span><i class="lg ov"></i>快车越行点（滚轮缩放时间轴，点击斜线高亮列车）</span>
      </div>
      <div class="dock-legend" v-else-if="activeView === 'profile'">
        <span><i class="lg mtn"></i>自然山体海拔</span>
        <span><i class="lg trk"></i>铁轨轨面坡度</span>
        <span><i class="lg brg"></i>跨谷/跨江大桥</span>
        <span><i class="lg tnl"></i>穿山隧道（滑动鼠标联动地图游标）</span>
      </div>

      <div class="dock-actions">
        <button class="dock-btn" @click="toggleExpand">{{ expanded ? '标准高度' : '展开大图' }}</button>
        <button class="dock-btn close" @click="$emit('close')">✕</button>
      </div>
    </header>

    <div ref="chartEl" class="dock-chart"></div>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts'

const props = defineProps({
  mareyData: { type: Object, default: null },
  profileData: { type: Object, default: null },
  activeView: { type: String, default: 'marey' },
  focusTarget: { type: Object, default: null },
  open: { type: Boolean, default: false },
  sidebarCollapsed: { type: Boolean, default: false }
})

const emit = defineEmits(['update:active-view', 'close', 'select-train', 'focus-point', 'hover-sample'])

const chartEl = ref(null)
const expanded = ref(false)
let chart = null
let resizeObserver = null

const visible = computed(() => props.open && Boolean(props.mareyData || props.profileData))

function formatClock(min) {
  const m = ((Math.round(min) % 1440) + 1440) % 1440
  return `${String(Math.floor(m / 60)).padStart(2, '0')}:${String(m % 60).padStart(2, '0')}`
}

function trainLineColor(type, dir) {
  const t = (type || '').toUpperCase()
  if (t === 'G' || t === 'THSR') return dir === 'DOWN' ? '#ef4444' : '#fb7185'
  if (t === 'D') return dir === 'DOWN' ? '#38bdf8' : '#7dd3fc'
  if (t === 'C' || t === 'S') return dir === 'DOWN' ? '#f59e0b' : '#fcd34d'
  return dir === 'DOWN' ? '#22c55e' : '#86efac'
}

function ensureChart() {
  if (!chartEl.value) return null
  if (!chart) {
    chart = echarts.init(chartEl.value)
    chart.on('click', (params) => {
      if (props.activeView === 'marey') {
        if (params.seriesType === 'lines' && params.data?.name) {
          emit('select-train', params.data.name)
        } else if (params.seriesType === 'scatter' && params.data?.ev) {
          emit('focus-point', { lon: params.data.ev.lon, lat: params.data.ev.lat })
          emit('select-train', params.data.ev.fastTrainNo)
        }
      } else if (props.activeView === 'profile' && params.data?.stop) {
        emit('focus-point', params.data.stop)
      }
    })
    chart.on('updateAxisPointer', (evt) => {
      if (props.activeView !== 'profile' || !props.profileData?.samples?.length) return
      const info = evt.axesInfo?.[0]
      if (!info || info.value == null) return
      const samples = props.profileData.samples
      const targetKm = Number(info.value)
      let lo = 0
      let hi = samples.length - 1
      while (lo < hi) {
        const mid = (lo + hi) >> 1
        if (samples[mid].km < targetKm) lo = mid + 1
        else hi = mid
      }
      emit('hover-sample', samples[lo])
    })
  }
  return chart
}

function renderActiveChart() {
  if (!visible.value) return
  const ins = ensureChart()
  if (!ins) return
  ins.clear()
  if (props.activeView === 'marey' && props.mareyData) {
    renderMarey(ins, props.mareyData)
  } else if (props.activeView === 'profile' && props.profileData) {
    renderProfile(ins, props.profileData)
  }
}

function renderMarey(ins, data) {
  const stations = data.stations || []
  const totalKm = Math.max(10, data.summary?.totalKm || 100)
  const step = Math.max(1, Math.ceil(stations.length / 13))
  const markLines = stations
    .filter((_, idx) => idx === 0 || idx === stations.length - 1 || idx % step === 0)
    .map((s) => ({
      yAxis: s.km,
      label: { formatter: `${s.name} (${s.km}km)`, position: 'insideStartTop', color: '#94a3b8', fontSize: 10 }
    }))

  const lineItems = (data.trains || []).map((t) => ({
    name: t.trainNo,
    trainType: t.trainType,
    direction: t.direction,
    coords: t.points,
    lineStyle: {
      color: trainLineColor(t.trainType, t.direction),
      width: 1.35,
      opacity: t.direction === 'DOWN' ? 0.82 : 0.5,
      type: t.direction === 'DOWN' ? 'solid' : 'dashed'
    }
  }))

  const ovItems = (data.overtakes || []).map((ev) => ({
    name: `${ev.fastTrainNo} 越行 ${ev.slowTrainNo}`,
    value: [ev.timeMin, ev.km],
    ev
  }))

  ins.setOption({
    backgroundColor: 'transparent',
    animation: false,
    grid: { left: 54, right: 24, top: 14, bottom: 42 },
    tooltip: {
      trigger: 'item',
      formatter: (p) => {
        if (p.seriesType === 'lines') {
          const d = p.data
          const pts = d.coords || []
          const t0 = pts.length ? formatClock(pts[0][0]) : ''
          const t1 = pts.length ? formatClock(pts[pts.length - 1][0]) : ''
          return `<strong>${d.name}</strong>（${d.direction === 'DOWN' ? '下行' : '上行'}）<br/>走廊时段：${t0} → ${t1}<br/>点击在地图贴轨高亮`
        }
        if (p.data?.ev) {
          const ev = p.data.ev
          return `<strong>⚡ 快车越行事件</strong><br/>${ev.timeStr} @ ${ev.stationName}<br/><strong>${ev.fastTrainNo}</strong> 越行 <strong>${ev.slowTrainNo}</strong>（待避 ${ev.dwellMin}m）`
        }
        return ''
      }
    },
    xAxis: {
      type: 'value',
      min: 0,
      max: 1480,
      interval: 60,
      axisLabel: { color: '#cbd5e1', fontSize: 10, formatter: (v) => formatClock(v) },
      splitLine: { lineStyle: { color: 'rgba(148,163,184,0.12)' } }
    },
    yAxis: {
      type: 'value',
      min: 0,
      max: totalKm,
      inverse: true,
      axisLabel: { color: '#94a3b8', fontSize: 10, formatter: '{value} km' },
      splitLine: { show: false }
    },
    dataZoom: [
      { type: 'inside', xAxisIndex: 0, filterMode: 'none' },
      {
        type: 'slider',
        xAxisIndex: 0,
        filterMode: 'none',
        height: 16,
        bottom: 6,
        startValue: 360,
        endValue: 1380,
        textStyle: { color: '#94a3b8' }
      }
    ],
    series: [
      {
        type: 'line',
        data: [],
        markLine: {
          silent: true,
          symbol: 'none',
          lineStyle: { color: 'rgba(148,163,184,0.22)', type: 'dashed' },
          data: markLines
        }
      },
      {
        name: '运行线',
        type: 'lines',
        coordinateSystem: 'cartesian2d',
        polyline: true,
        data: lineItems,
        emphasis: { lineStyle: { width: 3.2, opacity: 1 } }
      },
      {
        name: '越行点',
        type: 'scatter',
        symbol: 'diamond',
        symbolSize: 10,
        z: 10,
        itemStyle: { color: '#facc15', borderColor: '#0f172a', borderWidth: 1.5 },
        data: ovItems
      }
    ]
  })
}

function renderProfile(ins, data) {
  const samples = data.samples || []
  const stops = data.stops || []
  const totalKm = Math.max(5, data.stats?.totalKm || 100)

  const terrainPts = samples.map((s) => [s.km, s.terrainM])
  const trackPts = samples.map((s) => [s.km, s.trackM])
  const tunnelPts = samples.map((s) => [s.km, s.type === 'TUNNEL' ? s.trackM : null])
  const bridgePts = samples.map((s) => [s.km, s.type === 'BRIDGE' ? s.trackM : null])
  const stopStep = Math.max(1, Math.ceil(stops.length / 12))
  const stopPts = stops.map((st, idx) => ({
    name: st.stationName,
    value: [st.km, st.elevationM],
    stop: st,
    label: { show: idx === 0 || idx === stops.length - 1 || idx % stopStep === 0 }
  }))

  const ft = props.focusTarget
  const hasFocusKm = ft && ft.startKm != null && ft.endKm != null
  const focusColor = ft?.type === 'TUNNEL' ? '#c084fc' : ft?.type === 'BRIDGE' ? '#f59e0b' : '#ef4444'
  const focusPrefix = ft?.type === 'TUNNEL' ? '隧道 · ' : ft?.type === 'BRIDGE' ? '大桥 · ' : ''
  const focusMidKm = hasFocusKm ? (Number(ft.startKm) + Number(ft.endKm)) / 2 : null
  const focusSample = hasFocusKm
    ? samples.reduce((best, s) => {
        if (!best) return s
        return Math.abs(s.km - focusMidKm) < Math.abs(best.km - focusMidKm) ? s : best
      }, null)
    : null
  const focusLabel = hasFocusKm
    ? `${focusPrefix}${ft.name || ''} (K${ft.startKm}~K${ft.endKm})`
    : ''

  ins.setOption({
    backgroundColor: 'transparent',
    animation: false,
    grid: { left: 54, right: 24, top: 24, bottom: 42 },
    tooltip: {
      trigger: 'axis',
      formatter: (params) => {
        if (!params?.length) return ''
        const km = params[0].axisValue
        const s = samples.find((x) => Math.abs(x.km - km) < 0.05) || samples[params[0].dataIndex] || {}
        const tag =
          s.type === 'TUNNEL'
            ? `🟣 穿山隧道：${s.name || '山地隧道'}（埋深 ${Math.max(0, (s.terrainM || 0) - (s.trackM || 0))}m）`
            : s.type === 'BRIDGE'
              ? `🟠 高架/大桥：${s.name || '跨谷桥梁'}`
              : '🟢 路基段'
        return `<strong>里程 K${s.km ?? km} km</strong><br/>山体地表海拔：${s.terrainM ?? '-'} m<br/>铁轨轨面高程：${s.trackM ?? '-'} m<br/>${tag}`
      }
    },
    xAxis: {
      type: 'value',
      min: 0,
      max: totalKm,
      axisLabel: { color: '#cbd5e1', fontSize: 10, formatter: '{value} km' },
      splitLine: { lineStyle: { color: 'rgba(148,163,184,0.12)' } }
    },
    yAxis: {
      type: 'value',
      scale: true,
      axisLabel: { color: '#94a3b8', fontSize: 10, formatter: '{value} m' },
      splitLine: { lineStyle: { color: 'rgba(148,163,184,0.12)' } }
    },
    dataZoom: [
      { type: 'inside', xAxisIndex: 0 },
      { type: 'slider', xAxisIndex: 0, height: 16, bottom: 6, textStyle: { color: '#94a3b8' } }
    ],
    series: [
      {
        name: '山体海拔',
        type: 'line',
        smooth: 0.25,
        showSymbol: false,
        lineStyle: { color: '#94a3b8', width: 1.2 },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(148, 163, 184, 0.42)' },
            { offset: 1, color: 'rgba(30, 41, 59, 0.15)' }
          ])
        },
        data: terrainPts,
        markLine: hasFocusKm
          ? {
              silent: true,
              symbol: 'none',
              lineStyle: { color: focusColor, width: 2, type: 'dashed' },
              label: {
                show: true,
                position: 'insideEndTop',
                color: '#fff',
                backgroundColor: focusColor,
                padding: [2, 6],
                borderRadius: 3,
                fontSize: 10,
                formatter: focusLabel
              },
              data: [{ xAxis: focusMidKm }]
            }
          : undefined,
        markArea: hasFocusKm
          ? {
              silent: true,
              itemStyle: {
                color: ft?.type === 'TUNNEL' ? 'rgba(192,132,252,0.16)' : 'rgba(245,158,11,0.18)'
              },
              data: [[{ xAxis: Number(ft.startKm) }, { xAxis: Number(ft.endKm) }]]
            }
          : undefined,
        markPoint: focusSample
          ? {
              symbol: 'circle',
              symbolSize: 12,
              itemStyle: { color: '#ef4444', borderColor: '#ffffff', borderWidth: 2 },
              data: [{ coord: [focusSample.km, focusSample.trackM], name: focusLabel }]
            }
          : undefined
      },
      {
        name: '铁轨轨面',
        type: 'line',
        showSymbol: false,
        lineStyle: { color: '#38bdf8', width: 2.0 },
        data: trackPts
      },
      {
        name: '桥梁段',
        type: 'line',
        showSymbol: false,
        connectNulls: false,
        lineStyle: { color: '#f59e0b', width: 3.6 },
        data: bridgePts
      },
      {
        name: '隧道穿山段',
        type: 'line',
        showSymbol: false,
        connectNulls: false,
        lineStyle: { color: '#c084fc', width: 3.4, type: 'dashed' },
        data: tunnelPts
      },
      {
        name: '经停站',
        type: 'scatter',
        symbolSize: 7,
        z: 10,
        itemStyle: { color: '#facc15', borderColor: '#0f172a', borderWidth: 1.5 },
        label: { position: 'top', color: '#f8fafc', fontSize: 10, formatter: '{b}' },
        data: stopPts
      }
    ]
  })
}

function toggleExpand() {
  expanded.value = !expanded.value
  nextTick(() => chart?.resize())
}

watch(
  () => [props.open, props.activeView, props.mareyData, props.profileData, props.focusTarget, props.sidebarCollapsed],
  async () => {
    await nextTick()
    if (!visible.value) return
    chart?.resize()
    renderActiveChart()
  }
)

onMounted(() => {
  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => chart?.resize())
    if (chartEl.value) resizeObserver.observe(chartEl.value)
  }
  if (visible.value) renderActiveChart()
})

onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  chart?.dispose()
  chart = null
})
</script>

<style scoped>
.eng-dock {
  position: absolute;
  left: 16px;
  right: 16px;
  bottom: 46px;
  height: 310px;
  z-index: 920;
  background: rgba(15, 23, 42, 0.93);
  border: 1px solid var(--accent);
  border-radius: 12px;
  backdrop-filter: blur(14px);
  box-shadow: 0 -8px 30px rgba(0, 0, 0, 0.45);
  display: flex;
  flex-direction: column;
  transition: left 0.2s ease, height 0.2s ease;
}

.eng-dock.shifted {
  left: 382px;
}

.eng-dock.expanded {
  height: 60vh;
}

.dock-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 7px 12px;
  border-bottom: 1px solid var(--border-color);
  flex-wrap: wrap;
}

.dock-tabs,
.dock-actions,
.dock-legend {
  display: flex;
  align-items: center;
  gap: 8px;
}

.dock-tab {
  border: 1px solid var(--border-color);
  background: rgba(30, 41, 59, 0.7);
  color: var(--text-secondary);
  font-size: 12px;
  padding: 4px 10px;
  border-radius: 6px;
  cursor: pointer;
}

.dock-tab.active {
  border-color: var(--accent);
  color: var(--accent);
  background: rgba(56, 189, 248, 0.16);
  font-weight: 700;
}

.dock-legend {
  font-size: 11px;
  color: var(--text-secondary);
  flex-wrap: wrap;
}

.dock-legend span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.lg {
  display: inline-block;
  width: 10px;
  height: 3px;
  border-radius: 2px;
}
.lg.g { background: #ef4444; }
.lg.d { background: #38bdf8; }
.lg.c { background: #f59e0b; }
.lg.p { background: #22c55e; }
.lg.ov { width: 7px; height: 7px; background: #facc15; transform: rotate(45deg); }
.lg.mtn { height: 7px; background: rgba(148, 163, 184, 0.6); }
.lg.trk { background: #38bdf8; }
.lg.brg { background: #f59e0b; height: 4px; }
.lg.tnl { background: #c084fc; height: 4px; }

.dock-btn {
  border: 1px solid var(--border-color);
  background: var(--bg-card);
  color: var(--text-primary);
  font-size: 11px;
  padding: 3px 9px;
  border-radius: 6px;
  cursor: pointer;
}

.dock-btn.close:hover {
  border-color: #ef4444;
  color: #fca5a5;
}

.dock-chart {
  flex: 1;
  width: 100%;
  min-height: 0;
}
</style>
