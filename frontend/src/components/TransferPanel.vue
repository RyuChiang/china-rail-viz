<template>
  <div class="transfer-panel">
    <div class="form-card">
      <div class="od-row">
        <div class="od-inputs">
          <div class="field-wrap">
            <label class="field-label">起点站</label>
            <input
              v-model="fromQuery"
              class="field-input"
              placeholder="输入站名或城市（如 北京南）"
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
              placeholder="输入站名或城市（如 上海虹桥）"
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
        </div>

        <button class="swap-btn" title="互换起终点" @click="swapStations">⇅</button>
      </div>

      <div class="opt-row">
        <button
          :class="['chip-btn', { active: strategy === 'FASTEST' }]"
          @click="strategy = 'FASTEST'"
        >
          最快到达
        </button>
        <button
          :class="['chip-btn', { active: strategy === 'FEWEST_TRANSFERS' }]"
          @click="strategy = 'FEWEST_TRANSFERS'"
        >
          最少换乘
        </button>
        <label class="check-opt">
          <input type="checkbox" v-model="hsrOnly" />
          <span>仅高铁动车</span>
        </label>
        <label class="check-opt">
          <input type="checkbox" v-model="allowCityTransfer" />
          <span>允许同城换乘</span>
        </label>
      </div>

      <div class="action-row">
        <div class="time-wrap">
          <span>最早出发</span>
          <input v-model="departAfter" type="time" class="time-input" />
        </div>
        <button class="run-btn" :disabled="loading || !fromStation || !toStation" @click="runPlan">
          {{ loading ? '规划中...' : '规划路线' }}
        </button>
      </div>
    </div>

    <div v-if="errorMsg" class="tip-box">{{ errorMsg }}</div>

    <div v-if="plans.length" class="plan-list">
      <div class="list-head">
        <span>共推荐 {{ plans.length }} 套方案（点击在地图贴轨高亮）</span>
        <button v-if="selectedRank" class="mini-clear" @click="clearSelection">清除</button>
      </div>

      <div
        v-for="p in plans"
        :key="p.rank"
        :class="['plan-card', { active: selectedRank === p.rank }]"
        @click="selectPlan(p)"
      >
        <div class="plan-top">
          <span class="plan-badge">方案 {{ p.rank }}</span>
          <span class="plan-dur">{{ formatDur(p.totalDurationMin) }}</span>
          <span class="plan-tr">
            {{ p.transfers === 0 ? '直达' : `换乘 ${p.transfers} 次` }}
          </span>
        </div>

        <div class="seg-list">
          <div v-for="(seg, idx) in p.segments" :key="idx" class="seg-row">
            <template v-if="seg.kind === 'RIDE'">
              <span class="seg-dot" :style="{ backgroundColor: legColor(seg.legIndex) }"></span>
              <span class="seg-train">{{ seg.trainNo }}</span>
              <span class="seg-stations">{{ seg.fromStationName }} → {{ seg.toStationName }}</span>
              <span class="seg-time">{{ seg.departTime }}-{{ seg.arriveTime }}</span>
            </template>
            <template v-else>
              <span class="seg-transfer">
                ↻ {{ seg.note }} · 候车约 {{ formatDur(seg.waitMin) }}
              </span>
            </template>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { fetchTransferPlan, suggestAnalysisStations } from '../api/railApi'

const emit = defineEmits(['select-plan', 'clear-highlight'])

const LEG_COLORS = ['#38bdf8', '#f59e0b', '#10b981', '#a855f7']

const fromQuery = ref('')
const toQuery = ref('')
const fromStation = ref(null)
const toStation = ref(null)
const activeSuggest = ref('')
const suggestList = ref([])
let suggestTimer = null

const strategy = ref('FASTEST')
const hsrOnly = ref(false)
const allowCityTransfer = ref(true)
const departAfter = ref('')

const loading = ref(false)
const errorMsg = ref('')
const plans = ref([])
const selectedRank = ref(null)

function legColor(idx) {
  return LEG_COLORS[idx % LEG_COLORS.length]
}

function formatDur(minutes) {
  const m = Number(minutes || 0)
  const h = Math.floor(m / 60)
  const rem = m % 60
  return h > 0 ? `${h}h${rem}m` : `${rem}m`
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
  if (side === 'from') fromStation.value = null
  else toStation.value = null
  clearTimeout(suggestTimer)
  suggestTimer = setTimeout(() => {
    fetchSuggest(side === 'from' ? fromQuery.value : toQuery.value)
  }, 150)
}

function pickStation(side, st) {
  if (side === 'from') {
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

function swapStations() {
  const tmpS = fromStation.value
  const tmpQ = fromQuery.value
  fromStation.value = toStation.value
  fromQuery.value = toQuery.value
  toStation.value = tmpS
  toQuery.value = tmpQ
}

async function runPlan() {
  if (!fromStation.value || !toStation.value) return
  loading.value = true
  errorMsg.value = ''
  plans.value = []
  selectedRank.value = null
  try {
    const res = await fetchTransferPlan({
      fromStationId: fromStation.value.id,
      toStationId: toStation.value.id,
      strategy: strategy.value,
      departAfter: departAfter.value,
      allowCityTransfer: allowCityTransfer.value ? 'true' : 'false',
      hsrOnly: hsrOnly.value ? 'true' : 'false'
    })
    plans.value = res.plans || []
    if (!plans.value.length) {
      errorMsg.value = res.message || '未找到可达方案'
      emit('clear-highlight')
    } else {
      selectPlan(plans.value[0])
    }
  } catch (err) {
    errorMsg.value = err.message || '换乘规划请求失败'
  } finally {
    loading.value = false
  }
}

function selectPlan(plan) {
  selectedRank.value = plan.rank
  emit('select-plan', {
    fromStation: fromStation.value,
    toStation: toStation.value,
    plan
  })
}

function clearSelection() {
  selectedRank.value = null
  emit('clear-highlight')
}
</script>

<style scoped>
.transfer-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.form-card {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 10px;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 9px;
}

.od-row {
  display: flex;
  gap: 6px;
  align-items: center;
}

.od-inputs {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 7px;
  min-width: 0;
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
  max-height: 200px;
  overflow-y: auto;
  background: #0f172a;
  border: 1px solid var(--accent);
  border-radius: 7px;
  box-shadow: 0 8px 20px rgba(0, 0, 0, 0.45);
}

.suggest-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 6px 9px;
  font-size: 12px;
  cursor: pointer;
}

.suggest-item:hover {
  background: rgba(56, 189, 248, 0.16);
}

.s-name {
  color: var(--text-primary);
  font-weight: 600;
}

.s-meta {
  font-size: 11px;
  color: var(--text-secondary);
}

.swap-btn {
  width: 28px;
  height: 54px;
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.65);
  color: var(--accent);
  border-radius: 7px;
  cursor: pointer;
  font-size: 14px;
}

.swap-btn:hover {
  border-color: var(--accent);
}

.opt-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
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

.action-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}

.time-wrap {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
  color: var(--text-secondary);
}

.time-input {
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.75);
  color: var(--text-primary);
  border-radius: 6px;
  padding: 3px 6px;
  font-size: 11px;
}

.run-btn {
  border: none;
  background: var(--accent);
  color: #0f172a;
  font-weight: 700;
  font-size: 12px;
  padding: 6px 14px;
  border-radius: 7px;
  cursor: pointer;
}

.run-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.tip-box {
  font-size: 12px;
  color: #fca5a5;
  background: rgba(239, 68, 68, 0.12);
  border: 1px solid rgba(239, 68, 68, 0.35);
  border-radius: 7px;
  padding: 8px 10px;
}

.plan-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.list-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 11px;
  color: var(--text-secondary);
}

.mini-clear {
  border: 1px solid var(--border-color);
  background: transparent;
  color: var(--text-secondary);
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 5px;
  cursor: pointer;
}

.plan-card {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 9px;
  padding: 9px 10px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.plan-card:hover,
.plan-card.active {
  border-color: var(--accent);
  background: rgba(56, 189, 248, 0.08);
}

.plan-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.plan-badge {
  font-size: 11px;
  font-weight: 700;
  color: var(--accent);
  background: rgba(56, 189, 248, 0.18);
  padding: 1px 6px;
  border-radius: 5px;
}

.plan-dur {
  font-size: 13px;
  font-weight: 700;
  color: var(--text-primary);
}

.plan-tr {
  font-size: 11px;
  color: var(--text-secondary);
}

.seg-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.seg-row {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  color: var(--text-primary);
}

.seg-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}

.seg-train {
  font-weight: 700;
  color: #fde047;
  min-width: 44px;
}

.seg-stations {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.seg-time {
  color: var(--text-secondary);
  font-variant-numeric: tabular-nums;
}

.seg-transfer {
  padding-left: 12px;
  font-size: 11px;
  color: #86efac;
}
</style>
