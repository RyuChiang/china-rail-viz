<template>
  <div class="topo-panel">
    <div class="sub-switch">
      <button :class="['sub-btn', { active: subMode === 'hubs' }]" @click="switchSub('hubs')">
        枢纽拓扑排行
      </button>
      <button :class="['sub-btn', { active: subMode === 'disrupt' }]" @click="switchSub('disrupt')">
        枢纽中断仿真
      </button>
    </div>

    <!-- 1. 枢纽拓扑评估 -->
    <template v-if="subMode === 'hubs'">
      <div class="chip-row">
        <button
          v-for="r in regions"
          :key="r.value"
          :class="['chip-btn', { active: hubRegion === r.value }]"
          @click="selectRegion(r.value)"
        >
          {{ r.label }}
        </button>
      </div>

      <div class="action-bar">
        <span class="hint">综合车次频次 + 直达连通度 + Brandes 介数中心性</span>
        <button class="mini-btn" @click="loadHubs">刷新</button>
      </div>

      <div v-if="hubLoading" class="empty-tip">正在计算路网枢纽中心性...</div>
      <div v-else class="hub-list">
        <div
          v-for="h in hubs"
          :key="h.stationId"
          class="hub-card"
          @click="$emit('focus-point', h)"
        >
          <div class="hub-top">
            <span class="rank-pill">#{{ h.rank }}</span>
            <span class="hub-name">{{ h.name }}</span>
            <span class="hub-score">{{ h.score }} 分</span>
          </div>
          <div class="hub-metrics">
            <span>车次 {{ h.trainCount }}</span>
            <span>直达站 {{ h.degree }}</span>
            <span>介数 {{ h.betweenness }}</span>
          </div>
        </div>
      </div>
    </template>

    <!-- 2. 枢纽中断仿真 -->
    <template v-else>
      <div class="form-card">
        <div class="field-wrap">
          <label class="field-label">封锁站</label>
          <input
            v-model="blockedQuery"
            class="field-input"
            placeholder="模拟中断枢纽（如 郑州东、武汉）"
            @focus="openSuggest('blocked')"
            @input="onQueryInput('blocked')"
            @blur="closeSuggestLater"
          />
          <div v-if="activeSuggest === 'blocked' && suggestList.length" class="suggest-menu">
            <div
              v-for="st in suggestList"
              :key="st.id"
              class="suggest-item"
              @mousedown.prevent="pickStation('blocked', st)"
            >
              <span class="s-name">{{ st.name }}</span>
              <span class="s-meta">{{ st.city }} · {{ st.trainCount }}趟</span>
            </div>
          </div>
        </div>

        <div class="field-wrap">
          <label class="field-label">起点站</label>
          <input
            v-model="fromQuery"
            class="field-input"
            placeholder="可选：测绕行起点（如 北京西）"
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
          <label class="field-label">终点站</label>
          <input
            v-model="toQuery"
            class="field-input"
            placeholder="可选：测绕行终点（如 广州南）"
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

        <div class="btn-row">
          <button class="run-btn" :disabled="simLoading || !blockedStation" @click="runSim">
            {{ simLoading ? '推演中...' : '执行中断仿真' }}
          </button>
          <button v-if="simResult" class="mini-btn" @click="clearSim">清除</button>
        </div>
      </div>

      <div v-if="simError" class="tip-box">{{ simError }}</div>

      <div v-if="simResult" class="sim-card">
        <div class="sim-head">
          封锁 <strong>{{ simResult.blockedStation?.name }}</strong> 影响评估
        </div>
        <div class="impact-grid">
          <div class="imp-box">
            <div class="imp-num danger">{{ simResult.affectedTrainCount }}</div>
            <div class="imp-lbl">波及车次</div>
          </div>
          <div class="imp-box">
            <div class="imp-num warn">{{ simResult.affectedStationCount }}</div>
            <div class="imp-lbl">波及关联站</div>
          </div>
        </div>

        <div v-if="simResult.normalPath || simResult.detourPath" class="detour-box">
          <div class="detour-title">绕行对比（绿虚线原路 / 橙实线绕行）</div>
          <div v-if="simResult.normalPath" class="path-row">
            <span class="tag-ok">原路径</span>
            <span>{{ formatDur(simResult.normalPath.totalDurationMin) }}</span>
            <span class="p-chain">{{ simResult.normalPath.stationNames?.join(' → ') }}</span>
          </div>
          <div v-if="simResult.detourPath" class="path-row">
            <span class="tag-alt">绕行</span>
            <span>
              {{ formatDur(simResult.detourPath.totalDurationMin) }}
              <template v-if="simResult.delayMin != null">（+{{ formatDur(simResult.delayMin) }}）</template>
            </span>
            <span class="p-chain">{{ simResult.detourPath.stationNames?.join(' → ') }}</span>
          </div>
          <div v-else class="tip-mini">封锁该枢纽后，当前两站之间无可用绕行通道</div>
        </div>

        <div v-if="simResult.sampleAffectedTrains?.length" class="affected-list">
          <div class="sub-lbl">受影响代表车次（前 {{ simResult.sampleAffectedTrains.length }} 趟）</div>
          <div v-for="t in simResult.sampleAffectedTrains" :key="t.trainNo" class="aff-row">
            <span class="t-badge">{{ t.trainNo }}</span>
            <span>{{ t.originName }} → {{ t.destName }}</span>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { fetchDisruptionSim, fetchTopologyHubs, suggestAnalysisStations } from '../api/railApi'

const emit = defineEmits(['update-topology', 'focus-point', 'clear-highlight'])

const subMode = ref('hubs')
const hubRegion = ref('')
const hubLoading = ref(false)
const hubs = ref([])

const regions = [
  { label: '全网', value: '' },
  { label: '大陆', value: 'MAINLAND' },
  { label: '香港', value: 'HK' },
  { label: '台湾', value: 'TW' },
  { label: '老挝', value: 'LA' }
]

const blockedQuery = ref('')
const fromQuery = ref('')
const toQuery = ref('')
const blockedStation = ref(null)
const fromStation = ref(null)
const toStation = ref(null)
const activeSuggest = ref('')
const suggestList = ref([])
let suggestTimer = null

const simLoading = ref(false)
const simError = ref('')
const simResult = ref(null)

function formatDur(minutes) {
  const m = Number(minutes || 0)
  const h = Math.floor(m / 60)
  const rem = m % 60
  return h > 0 ? `${h}h${rem}m` : `${rem}m`
}

async function loadHubs() {
  hubLoading.value = true
  try {
    const res = await fetchTopologyHubs({ regionType: hubRegion.value, topN: 30 })
    hubs.value = res.hubs || []
    emit('update-topology', { mode: 'hubs', hubs: hubs.value, regionType: hubRegion.value })
  } catch {
    hubs.value = []
  } finally {
    hubLoading.value = false
  }
}

function selectRegion(val) {
  hubRegion.value = val
  loadHubs()
}

function switchSub(mode) {
  subMode.value = mode
  if (mode === 'hubs') {
    if (hubs.value.length) {
      emit('update-topology', { mode: 'hubs', hubs: hubs.value, regionType: hubRegion.value })
    } else {
      loadHubs()
    }
  } else if (simResult.value) {
    emit('update-topology', { mode: 'disrupt', disruption: simResult.value })
  }
}

async function fetchSuggest(kw) {
  try {
    suggestList.value = await suggestAnalysisStations(kw, 10)
  } catch {
    suggestList.value = []
  }
}

function openSuggest(which) {
  activeSuggest.value = which
  const kw = which === 'blocked' ? blockedQuery.value : which === 'from' ? fromQuery.value : toQuery.value
  fetchSuggest(kw)
}

function onQueryInput(which) {
  activeSuggest.value = which
  if (which === 'blocked') blockedStation.value = null
  else if (which === 'from') fromStation.value = null
  else toStation.value = null
  clearTimeout(suggestTimer)
  suggestTimer = setTimeout(() => {
    const kw = which === 'blocked' ? blockedQuery.value : which === 'from' ? fromQuery.value : toQuery.value
    fetchSuggest(kw)
  }, 150)
}

function pickStation(which, st) {
  if (which === 'blocked') {
    blockedStation.value = st
    blockedQuery.value = st.name
  } else if (which === 'from') {
    fromStation.value = st
    fromQuery.value = st.name
  } else {
    toStation.value = st
    toQuery.value = st.name
  }
  activeSuggest.value = ''
}

function closeSuggestLater() {
  setTimeout(() => {
    activeSuggest.value = ''
  }, 160)
}

async function runSim() {
  if (!blockedStation.value) return
  simLoading.value = true
  simError.value = ''
  try {
    const params = { blockedStationId: blockedStation.value.id }
    if (fromStation.value && toStation.value) {
      params.fromStationId = fromStation.value.id
      params.toStationId = toStation.value.id
    }
    const res = await fetchDisruptionSim(params)
    simResult.value = res
    emit('update-topology', { mode: 'disrupt', disruption: res })
  } catch (err) {
    simError.value = err.message || '中断仿真失败'
  } finally {
    simLoading.value = false
  }
}

function clearSim() {
  simResult.value = null
  emit('clear-highlight')
}

onMounted(() => {
  loadHubs()
})
</script>

<style scoped>
.topo-panel {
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

.chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.chip-btn {
  border: 1px solid var(--border-color);
  background: var(--bg-card);
  color: var(--text-secondary);
  font-size: 11px;
  padding: 3px 8px;
  border-radius: 999px;
  cursor: pointer;
}

.chip-btn.active {
  border-color: var(--accent);
  color: var(--accent);
  background: rgba(56, 189, 248, 0.14);
}

.action-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 6px;
}

.hint {
  font-size: 11px;
  color: var(--text-secondary);
}

.mini-btn {
  border: 1px solid var(--border-color);
  background: transparent;
  color: var(--text-secondary);
  font-size: 11px;
  padding: 3px 8px;
  border-radius: 5px;
  cursor: pointer;
}

.hub-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.hub-card {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 8px;
  padding: 8px 10px;
  cursor: pointer;
}

.hub-card:hover {
  border-color: var(--accent);
}

.hub-top {
  display: flex;
  align-items: center;
  gap: 6px;
}

.rank-pill {
  font-size: 11px;
  font-weight: 700;
  color: #facc15;
  min-width: 24px;
}

.hub-name {
  flex: 1;
  font-size: 13px;
  font-weight: 600;
  color: var(--text-primary);
}

.hub-score {
  font-size: 12px;
  font-weight: 700;
  color: var(--accent);
}

.hub-metrics {
  margin-top: 4px;
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: var(--text-secondary);
}

.form-card,
.sim-card {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 10px;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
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

.btn-row {
  display: flex;
  justify-content: flex-end;
  gap: 6px;
}

.run-btn {
  border: none;
  background: #ef4444;
  color: #ffffff;
  font-weight: 700;
  font-size: 12px;
  padding: 6px 14px;
  border-radius: 7px;
  cursor: pointer;
}

.run-btn:disabled { opacity: 0.45; cursor: not-allowed; }

.sim-head { font-size: 13px; color: var(--text-primary); }

.impact-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.imp-box {
  background: rgba(15, 23, 42, 0.65);
  border: 1px solid var(--border-color);
  border-radius: 7px;
  padding: 8px;
  text-align: center;
}

.imp-num { font-size: 18px; font-weight: 700; }
.imp-num.danger { color: #f87171; }
.imp-num.warn { color: #facc15; }
.imp-lbl { font-size: 11px; color: var(--text-secondary); margin-top: 2px; }

.detour-box {
  background: rgba(15, 23, 42, 0.55);
  border-radius: 7px;
  padding: 8px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.detour-title { font-size: 11px; font-weight: 600; color: var(--accent); }

.path-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  color: var(--text-primary);
}

.tag-ok {
  background: rgba(34, 197, 94, 0.2);
  color: #86efac;
  padding: 1px 5px;
  border-radius: 4px;
}

.tag-alt {
  background: rgba(245, 158, 11, 0.2);
  color: #fcd34d;
  padding: 1px 5px;
  border-radius: 4px;
}

.p-chain { width: 100%; color: var(--text-secondary); font-size: 11px; }

.affected-list { display: flex; flex-direction: column; gap: 4px; }
.sub-lbl { font-size: 11px; color: var(--text-secondary); }

.aff-row {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
  color: var(--text-primary);
}

.t-badge {
  background: rgba(239, 68, 68, 0.18);
  color: #fca5a5;
  padding: 1px 5px;
  border-radius: 4px;
  font-weight: 700;
}

.tip-box {
  font-size: 12px;
  color: #fca5a5;
  background: rgba(239, 68, 68, 0.12);
  border: 1px solid rgba(239, 68, 68, 0.35);
  border-radius: 7px;
  padding: 8px;
}

.tip-mini { font-size: 11px; color: #fca5a5; }
.empty-tip { text-align: center; font-size: 12px; color: var(--text-secondary); padding: 16px 0; }
</style>
