<template>
  <div class="eng-panel">
    <div class="sub-switch">
      <button :class="['sub-btn', { active: subMode === 'marey' }]" @click="switchMode('marey')">
        列车运行图
      </button>
      <button :class="['sub-btn', { active: subMode === 'profile' }]" @click="switchMode('profile')">
        海拔桥隧剖面
      </button>
    </div>

    <!-- 1. 列车运行图（马兰图）与越行分析 -->
    <template v-if="subMode === 'marey'">
      <div class="form-card">
        <div class="sec-label">经典干线走廊一键出图</div>
        <div class="preset-grid">
          <button
            v-for="c in corridors"
            :key="c.id"
            :class="['preset-btn', { active: activeCorridorId === c.id }]"
            @click="pickPreset(c)"
          >
            {{ c.title.split('（')[0] }}
          </button>
        </div>

        <div class="sec-label">或自定义起终点走廊</div>
        <div class="field-wrap">
          <label class="field-label">走廊起</label>
          <input
            v-model="fromQuery"
            class="field-input"
            placeholder="起点站（如 北京南）"
            @focus="openSuggest('from')"
            @input="onQueryInput('from')"
            @blur="closeSuggestLater"
          />
          <div v-if="activeSuggest === 'from' && suggestList.length" class="suggest-menu">
            <div
              v-for="st in suggestList"
              :key="st.id"
              class="suggest-item"
              @mousedown.prevent="pickStation('from', st)"
            >
              <span class="s-name">{{ st.name }}</span>
              <span class="s-meta">{{ st.city }} · {{ st.trainCount }}趟</span>
            </div>
          </div>
        </div>

        <div class="field-wrap">
          <label class="field-label">走廊终</label>
          <input
            v-model="toQuery"
            class="field-input"
            placeholder="终点站（如 上海虹桥）"
            @focus="openSuggest('to')"
            @input="onQueryInput('to')"
            @blur="closeSuggestLater"
          />
          <div v-if="activeSuggest === 'to' && suggestList.length" class="suggest-menu">
            <div
              v-for="st in suggestList"
              :key="st.id"
              class="suggest-item"
              @mousedown.prevent="pickStation('to', st)"
            >
              <span class="s-name">{{ st.name }}</span>
              <span class="s-meta">{{ st.city }} · {{ st.trainCount }}趟</span>
            </div>
          </div>
        </div>

        <div class="opt-row">
          <button
            v-for="d in dirOpts"
            :key="d.val"
            :class="['chip-btn', { active: direction === d.val }]"
            @click="changeDir(d.val)"
          >
            {{ d.label }}
          </button>
          <label class="check-opt">
            <input type="checkbox" v-model="hsrOnly" @change="reloadMareyIfReady" />
            <span>仅高铁动车</span>
          </label>
        </div>

        <button class="run-btn" :disabled="mareyLoading || !fromId || !toId" @click="loadMarey">
          {{ mareyLoading ? '正在绘制运行图...' : '生成列车运行图' }}
        </button>
      </div>

      <div v-if="mareyError" class="tip-box">{{ mareyError }}</div>

      <div v-if="mareyData?.summary" class="summary-card">
        <div class="sum-title">
          {{ mareyData.fromStationName }} ↔ {{ mareyData.toStationName }}
          （{{ mareyData.summary.totalKm }} km · {{ mareyData.summary.stationCount }} 站）
        </div>
        <div class="kpi-grid">
          <div class="kpi-box">
            <span class="k-num">{{ mareyData.summary.downTrainCount }} / {{ mareyData.summary.upTrainCount }}</span>
            <span class="k-lbl">下行 / 上行车次</span>
          </div>
          <div class="kpi-box">
            <span class="k-num warn">{{ mareyData.summary.overtakeCount }}</span>
            <span class="k-lbl">快车越行次数</span>
          </div>
          <div class="kpi-box">
            <span class="k-num">{{ mareyData.summary.peakHourTrains }} 趟</span>
            <span class="k-lbl">高峰 {{ mareyData.summary.peakHour }}</span>
          </div>
          <div class="kpi-box">
            <span class="k-num">{{ mareyData.summary.minHeadwayMin || '-' }}m</span>
            <span class="k-lbl">最小发车间隔</span>
          </div>
        </div>
      </div>

      <div v-if="mareyData?.overtakes?.length" class="list-section">
        <div class="sec-label">快车越行慢车事件（点击定位车站并高亮快车）</div>
        <div class="event-list">
          <div
            v-for="(ev, idx) in mareyData.overtakes.slice(0, 50)"
            :key="idx"
            class="event-card"
            @click="onOvertakeClick(ev)"
          >
            <div class="ev-top">
              <span class="ev-clock">{{ ev.timeStr }}</span>
              <span class="ev-st">{{ ev.stationName }}</span>
              <span class="ev-dir">{{ ev.direction === 'DOWN' ? '下行' : '上行' }}</span>
            </div>
            <div class="ev-desc">
              <strong class="fast">{{ ev.fastTrainNo }}</strong> 越行
              <strong class="slow">{{ ev.slowTrainNo }}</strong>（待避 {{ ev.dwellMin }}m）
            </div>
          </div>
        </div>
      </div>
    </template>

    <!-- 2. 路线海拔地形纵剖面 & 桥隧透视 -->
    <template v-else>
      <div class="form-card">
        <div class="sec-label">输入车次生成海拔与桥隧纵剖面</div>
        <div class="search-row">
          <input
            v-model="profileTrainInput"
            class="field-input"
            placeholder="输入车次号（如 D1921、D87、Z21、G1）"
            @keyup.enter="loadProfile(profileTrainInput)"
          />
          <button
            class="run-btn compact"
            :disabled="profileLoading || !profileTrainInput.trim()"
            @click="loadProfile(profileTrainInput)"
          >
            {{ profileLoading ? '采样中...' : '生成剖面' }}
          </button>
        </div>

        <div class="sec-label">超级工程代表路线快捷体验</div>
        <div class="preset-grid">
          <button
            v-for="p in sampleTrains"
            :key="p.no"
            :class="['preset-btn', { active: profileData?.trainNo === p.no }]"
            @click="loadProfile(p.no)"
          >
            {{ p.label }}
          </button>
        </div>
      </div>

      <div v-if="profileError" class="tip-box">{{ profileError }}</div>

      <div v-if="profileData?.stats" class="summary-card">
        <div class="sum-title">
          {{ profileData.trainNo }}（{{ profileData.originStationName }} → {{ profileData.destStationName }}）
        </div>
        <div class="kpi-grid">
          <div class="kpi-box">
            <span class="k-num warn">{{ profileData.stats.bridgeTunnelRatio }}%</span>
            <span class="k-lbl">全程桥隧比</span>
          </div>
          <div class="kpi-box">
            <span class="k-num">{{ profileData.stats.maxElevationM }}m</span>
            <span class="k-lbl">最高山体海拔</span>
          </div>
          <div class="kpi-box">
            <span class="k-num bridge">{{ profileData.stats.bridgeKm }} km</span>
            <span class="k-lbl">桥梁总里程</span>
          </div>
          <div class="kpi-box">
            <span class="k-num tunnel">{{ profileData.stats.tunnelKm }} km</span>
            <span class="k-lbl">隧道总里程</span>
          </div>
        </div>
      </div>

      <div v-if="profileData?.topStructures?.length" class="list-section">
        <div class="sec-label">沿线控制性特大桥与长隧道（点击地图定位）</div>
        <div class="event-list">
          <div
            v-for="(st, idx) in profileData.topStructures"
            :key="idx"
            class="event-card"
            @click="$emit('focus-point', st)"
          >
            <div class="ev-top">
              <span :class="['struct-tag', st.type === 'TUNNEL' ? 'tn' : 'br']">
                {{ st.type === 'TUNNEL' ? '隧道' : '大桥' }}
              </span>
              <span class="ev-st">{{ st.name }}</span>
              <span class="ev-len">{{ st.lengthKm }} km</span>
            </div>
            <div class="ev-desc">
              K{{ st.startKm }} ~ K{{ st.endKm }} ·
              {{ st.type === 'TUNNEL' ? `最大埋深约 ${st.maxReliefM}m` : `跨越落差约 ${st.maxReliefM}m` }}
            </div>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>

<script setup>
import { onMounted, ref, watch } from 'vue'
import {
  fetchMareyGraph,
  fetchPresetCorridors,
  fetchTrainElevationProfile,
  suggestAnalysisStations
} from '../api/railApi'

const props = defineProps({
  externalProfileTrainNo: { type: String, default: '' }
})

const emit = defineEmits([
  'update-marey',
  'update-profile',
  'select-train',
  'focus-point'
])

const subMode = ref('marey')
const corridors = ref([])
const activeCorridorId = ref('')
const fromId = ref(null)
const toId = ref(null)
const fromQuery = ref('')
const toQuery = ref('')

const activeSuggest = ref('')
const suggestList = ref([])
let suggestTimer = null

const direction = ref('ALL')
const hsrOnly = ref(false)
const dirOpts = [
  { label: '上下行同图', val: 'ALL' },
  { label: '仅下行', val: 'DOWN' },
  { label: '仅上行', val: 'UP' }
]

const mareyLoading = ref(false)
const mareyError = ref('')
const mareyData = ref(null)

const profileTrainInput = ref('')
const profileLoading = ref(false)
const profileError = ref('')
const profileData = ref(null)

const sampleTrains = [
  { no: 'D1921', label: '西成穿秦岭 D1921' },
  { no: 'D87', label: '中老跨国 D87' },
  { no: 'D1851', label: '贵广超级桥隧 D1851' },
  { no: 'Z21', label: '青藏进藏 Z21' },
  { no: 'G1', label: '京沪标杆 G1' },
  { no: 'THSR-0803', label: '台湾高铁 0803' }
]

function switchMode(m) {
  subMode.value = m
  if (m === 'marey' && mareyData.value) {
    emit('update-marey', mareyData.value)
  } else if (m === 'profile' && profileData.value) {
    emit('update-profile', profileData.value)
  }
}

async function initCorridors() {
  try {
    corridors.value = await fetchPresetCorridors()
    if (corridors.value.length && !fromId.value) {
      pickPreset(corridors.value[0])
    }
  } catch {
    corridors.value = []
  }
}

function pickPreset(c) {
  activeCorridorId.value = c.id
  fromId.value = c.fromStationId
  toId.value = c.toStationId
  fromQuery.value = c.fromStationName
  toQuery.value = c.toStationName
  loadMarey()
}

function changeDir(val) {
  direction.value = val
  reloadMareyIfReady()
}

function reloadMareyIfReady() {
  if (fromId.value && toId.value) {
    loadMarey()
  }
}

async function loadMarey() {
  if (!fromId.value || !toId.value) return
  mareyLoading.value = true
  mareyError.value = ''
  try {
    const res = await fetchMareyGraph({
      fromStationId: fromId.value,
      toStationId: toId.value,
      direction: direction.value,
      hsrOnly: hsrOnly.value ? 'true' : 'false'
    })
    mareyData.value = res
    if (res.message && (!res.trains || !res.trains.length)) {
      mareyError.value = res.message
    } else {
      emit('update-marey', res)
    }
  } catch (err) {
    mareyError.value = err.message || '运行图加载失败'
  } finally {
    mareyLoading.value = false
  }
}

function onOvertakeClick(ev) {
  emit('focus-point', { lon: ev.lon, lat: ev.lat })
  emit('select-train', ev.fastTrainNo)
}

async function loadProfile(trainNo) {
  const no = (trainNo || '').trim()
  if (!no) return
  subMode.value = 'profile'
  profileTrainInput.value = no
  profileLoading.value = true
  profileError.value = ''
  try {
    const res = await fetchTrainElevationProfile(no)
    profileData.value = res
    emit('update-profile', res)
  } catch (err) {
    profileError.value = `未找到车次 ${no} 或高程采样失败`
  } finally {
    profileLoading.value = false
  }
}

async function fetchSuggest(kw) {
  try {
    suggestList.value = await suggestAnalysisStations(kw, 10)
  } catch {
    suggestList.value = []
  }
}

function openSuggest(side) {
  activeSuggest.value = side
  fetchSuggest(side === 'from' ? fromQuery.value : toQuery.value)
}

function onQueryInput(side) {
  activeSuggest.value = side
  activeCorridorId.value = ''
  if (side === 'from') fromId.value = null
  else toId.value = null
  clearTimeout(suggestTimer)
  suggestTimer = setTimeout(() => {
    fetchSuggest(side === 'from' ? fromQuery.value : toQuery.value)
  }, 150)
}

function pickStation(side, st) {
  activeCorridorId.value = ''
  if (side === 'from') {
    fromId.value = st.id
    fromQuery.value = st.name
  } else {
    toId.value = st.id
    toQuery.value = st.name
  }
  activeSuggest.value = ''
}

function closeSuggestLater() {
  setTimeout(() => {
    activeSuggest.value = ''
  }, 160)
}

watch(
  () => props.externalProfileTrainNo,
  (no) => {
    if (no) {
      loadProfile(no)
    }
  },
  { immediate: true }
)

onMounted(() => {
  initCorridors()
})
</script>

<style scoped>
.eng-panel {
  display: flex;
  flex-direction: column;
  gap: 9px;
}

.sub-switch {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}

.sub-btn {
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.6);
  color: var(--text-secondary);
  padding: 6px;
  border-radius: 7px;
  font-size: 12px;
  cursor: pointer;
}

.sub-btn.active {
  background: var(--accent);
  border-color: var(--accent);
  color: #0f172a;
  font-weight: 600;
}

.form-card,
.summary-card {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 10px;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sec-label {
  font-size: 11px;
  font-weight: 600;
  color: var(--text-secondary);
}

.preset-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 5px;
}

.preset-btn {
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.6);
  color: var(--text-primary);
  font-size: 11px;
  padding: 5px 6px;
  border-radius: 6px;
  cursor: pointer;
  text-align: left;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.preset-btn:hover,
.preset-btn.active {
  border-color: var(--accent);
  color: var(--accent);
  background: rgba(56, 189, 248, 0.14);
}

.field-wrap {
  position: relative;
  display: flex;
  align-items: center;
  gap: 6px;
}

.field-label {
  width: 42px;
  font-size: 11px;
  color: var(--text-secondary);
  flex-shrink: 0;
}

.field-input {
  flex: 1;
  min-width: 0;
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.75);
  color: var(--text-primary);
  border-radius: 6px;
  padding: 6px 8px;
  font-size: 12px;
  outline: none;
}

.field-input:focus {
  border-color: var(--accent);
}

.search-row {
  display: flex;
  gap: 6px;
}

.suggest-menu {
  position: absolute;
  top: calc(100% + 2px);
  left: 48px;
  right: 0;
  z-index: 40;
  max-height: 190px;
  overflow-y: auto;
  background: #0f172a;
  border: 1px solid var(--accent);
  border-radius: 7px;
  box-shadow: 0 8px 20px rgba(0, 0, 0, 0.45);
}

.suggest-item {
  display: flex;
  justify-content: space-between;
  padding: 6px 9px;
  font-size: 12px;
  cursor: pointer;
}

.suggest-item:hover {
  background: rgba(56, 189, 248, 0.16);
}

.s-name { color: var(--text-primary); font-weight: 600; }
.s-meta { font-size: 11px; color: var(--text-secondary); }

.opt-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px 8px;
}

.chip-btn {
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.6);
  color: var(--text-secondary);
  font-size: 11px;
  padding: 3px 8px;
  border-radius: 999px;
  cursor: pointer;
}

.chip-btn.active {
  border-color: var(--accent);
  color: var(--accent);
  background: rgba(56, 189, 248, 0.15);
}

.check-opt {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  color: var(--text-secondary);
  cursor: pointer;
}

.run-btn {
  border: none;
  background: var(--accent);
  color: #0f172a;
  font-weight: 700;
  font-size: 12px;
  padding: 7px 12px;
  border-radius: 7px;
  cursor: pointer;
}

.run-btn.compact {
  padding: 6px 11px;
  white-space: nowrap;
}

.run-btn:disabled { opacity: 0.45; cursor: not-allowed; }

.sum-title {
  font-size: 12px;
  font-weight: 700;
  color: var(--text-primary);
}

.kpi-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}

.kpi-box {
  background: rgba(15, 23, 42, 0.6);
  border: 1px solid var(--border-color);
  border-radius: 7px;
  padding: 6px 8px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.k-num { font-size: 14px; font-weight: 700; color: var(--accent); }
.k-num.warn { color: #facc15; }
.k-num.bridge { color: #f59e0b; }
.k-num.tunnel { color: #a855f7; }
.k-lbl { font-size: 10px; color: var(--text-secondary); }

.list-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.event-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.event-card {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 7px;
  padding: 7px 9px;
  cursor: pointer;
  font-size: 11px;
}

.event-card:hover {
  border-color: var(--accent);
}

.ev-top {
  display: flex;
  align-items: center;
  gap: 6px;
}

.ev-clock {
  font-weight: 700;
  color: #fde047;
  font-variant-numeric: tabular-nums;
}

.ev-st {
  flex: 1;
  font-weight: 600;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ev-dir,
.ev-len {
  color: var(--text-secondary);
}

.ev-desc {
  margin-top: 3px;
  color: var(--text-secondary);
}

.fast { color: #f87171; }
.slow { color: #38bdf8; }

.struct-tag {
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 10px;
  font-weight: 700;
}

.struct-tag.tn {
  background: rgba(168, 85, 247, 0.22);
  color: #d8b4fe;
}

.struct-tag.br {
  background: rgba(245, 158, 11, 0.22);
  color: #fcd34d;
}

.tip-box {
  font-size: 12px;
  color: #fca5a5;
  background: rgba(239, 68, 68, 0.12);
  border: 1px solid rgba(239, 68, 68, 0.35);
  border-radius: 7px;
  padding: 8px;
}
</style>
