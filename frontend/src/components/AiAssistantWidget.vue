<template>
  <div class="ai-widget-wrap">
    <!-- 折叠状态悬浮按钮 -->
    <button v-if="!open" class="ai-fab" title="打开 AI 路网助手" @click="toggleOpen">
      <span class="fab-icon">✦</span>
      <span class="fab-text">AI 路网助手</span>
    </button>

    <!-- 展开对话面板 -->
    <div v-else class="ai-panel">
      <div class="ai-header">
        <div class="ai-title-box">
          <span class="ai-title">✦ AI 路网助手</span>
          <span class="ai-badge" :class="status.mode === 'LLM' ? 'llm' : 'local'">
            {{ status.mode === 'LLM' ? status.model : '本地规则模式' }}
          </span>
        </div>
        <div class="ai-header-actions">
          <button
            v-if="messages.length > 0"
            class="ai-clear"
            title="清空聊天记录"
            :disabled="loading"
            @click="clearMessages"
          >
            清空
          </button>
          <button class="ai-close" title="收起" @click="open = false">×</button>
        </div>
      </div>

      <div ref="msgBox" class="ai-messages">
        <div v-if="messages.length === 0" class="ai-welcome">
          <div class="welcome-title">直接用中文问我，自动调真实路网并联动地图：</div>
          <div class="quick-list">
            <button v-for="q in quickPrompts" :key="q" class="quick-btn" @click="ask(q)">
              {{ q }}
            </button>
          </div>
        </div>

        <div
          v-for="(m, idx) in messages"
          :key="idx"
          :class="['ai-msg', m.role === 'user' ? 'user' : 'bot']"
        >
          <div class="msg-bubble">{{ m.text }}</div>
        </div>

        <div v-if="loading" class="ai-msg bot">
          <div class="msg-bubble loading">正在调用路网分析工具...</div>
        </div>
      </div>

      <div class="ai-input-row">
        <input
          v-model="draft"
          class="ai-input"
          placeholder="如：北京南 4 小时高铁能到哪"
          :disabled="loading"
          @keyup.enter="submit"
        />
        <button class="ai-send" :disabled="loading || !draft.trim()" @click="submit">发送</button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { nextTick, onMounted, reactive, ref } from 'vue'
import { fetchAiStatus, sendAiChat } from '../api/railApi'

const emit = defineEmits(['ai-action'])

const open = ref(false)
const draft = ref('')
const loading = ref(false)
const msgBox = ref(null)
const messages = ref([])

const status = reactive({
  llmConfigured: false,
  mode: 'LOCAL',
  model: '本地规则模式'
})

const quickPrompts = [
  'Z21 海拔剖面',
  '从成都东到上海虹桥怎么换乘',
  '北京南 4 小时高铁能到哪',
  '核心枢纽排行',
  '封锁郑州东站会怎样'
]

async function loadStatus() {
  try {
    const res = await fetchAiStatus()
    Object.assign(status, res)
  } catch {
    // 后端未启动时保持默认展示
  }
}

function toggleOpen() {
  open.value = true
  loadStatus()
}

function clearMessages() {
  messages.value = []
  draft.value = ''
}

function scrollBottom() {
  nextTick(() => {
    if (msgBox.value) {
      msgBox.value.scrollTop = msgBox.value.scrollHeight
    }
  })
}

async function ask(text) {
  const q = (text || '').trim()
  if (!q || loading.value) return
  messages.value.push({ role: 'user', text: q })
  draft.value = ''
  loading.value = true
  scrollBottom()

  try {
    const res = await sendAiChat(q)
    if (res.mode) status.mode = res.mode
    if (res.model) status.model = res.model
    messages.value.push({ role: 'bot', text: res.reply || '已完成查询。' })
    if (res.action) {
      emit('ai-action', res.action)
    }
  } catch (err) {
    messages.value.push({ role: 'bot', text: `调用失败：${err.message}，请确认后端已重启。` })
  } finally {
    loading.value = false
    scrollBottom()
  }
}

function submit() {
  ask(draft.value)
}

onMounted(() => {
  loadStatus()
})
</script>

<style scoped>
.ai-widget-wrap {
  position: fixed;
  right: 54px;
  bottom: 24px;
  z-index: 1200;
}

.ai-fab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 14px;
  border-radius: 999px;
  border: 1px solid rgba(56, 189, 248, 0.55);
  background: rgba(15, 23, 42, 0.92);
  color: #e0f2fe;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  box-shadow: 0 8px 24px rgba(2, 6, 23, 0.45);
  backdrop-filter: blur(8px);
  transition: transform 0.15s ease, border-color 0.15s ease;
}

.ai-fab:hover {
  transform: translateY(-1px);
  border-color: #38bdf8;
}

.fab-icon {
  color: #38bdf8;
}

.ai-panel {
  width: 340px;
  height: 430px;
  display: flex;
  flex-direction: column;
  border-radius: 12px;
  border: 1px solid rgba(56, 189, 248, 0.4);
  background: rgba(15, 23, 42, 0.95);
  color: #e2e8f0;
  box-shadow: 0 14px 36px rgba(2, 6, 23, 0.6);
  backdrop-filter: blur(10px);
  overflow: hidden;
}

.ai-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.18);
  background: rgba(30, 41, 59, 0.7);
}

.ai-title-box {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ai-title {
  font-size: 13px;
  font-weight: 600;
  color: #f8fafc;
}

.ai-badge {
  font-size: 10px;
  padding: 2px 6px;
  border-radius: 999px;
}

.ai-badge.llm {
  background: rgba(34, 197, 94, 0.2);
  color: #86efac;
  border: 1px solid rgba(34, 197, 94, 0.35);
}

.ai-badge.local {
  background: rgba(56, 189, 248, 0.16);
  color: #7dd3fc;
  border: 1px solid rgba(56, 189, 248, 0.35);
}

.ai-header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ai-clear {
  border: 1px solid rgba(148, 163, 184, 0.3);
  background: transparent;
  color: #cbd5e1;
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 6px;
  cursor: pointer;
}

.ai-clear:hover:not(:disabled) {
  border-color: #38bdf8;
  color: #e0f2fe;
}

.ai-clear:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.ai-close {
  border: none;
  background: transparent;
  color: #94a3b8;
  font-size: 18px;
  line-height: 1;
  cursor: pointer;
}

.ai-close:hover {
  color: #f8fafc;
}

.ai-messages {
  flex: 1;
  padding: 10px 12px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ai-welcome {
  font-size: 12px;
  color: #cbd5e1;
}

.welcome-title {
  margin-bottom: 8px;
}

.quick-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.quick-btn {
  border: 1px solid rgba(148, 163, 184, 0.3);
  background: rgba(30, 41, 59, 0.85);
  color: #e2e8f0;
  font-size: 11px;
  padding: 5px 8px;
  border-radius: 8px;
  cursor: pointer;
}

.quick-btn:hover {
  border-color: #38bdf8;
  color: #bae6fd;
}

.ai-msg {
  display: flex;
}

.ai-msg.user {
  justify-content: flex-end;
}

.ai-msg.bot {
  justify-content: flex-start;
}

.msg-bubble {
  max-width: 88%;
  padding: 7px 10px;
  border-radius: 10px;
  font-size: 12px;
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-word;
}

.ai-msg.user .msg-bubble {
  background: #0284c7;
  color: #ffffff;
}

.ai-msg.bot .msg-bubble {
  background: rgba(30, 41, 59, 0.92);
  color: #e2e8f0;
  border: 1px solid rgba(148, 163, 184, 0.2);
}

.msg-bubble.loading {
  color: #94a3b8;
}

.ai-input-row {
  display: flex;
  gap: 6px;
  padding: 8px 10px;
  border-top: 1px solid rgba(148, 163, 184, 0.18);
  background: rgba(15, 23, 42, 0.9);
}

.ai-input {
  flex: 1;
  min-width: 0;
  border-radius: 8px;
  border: 1px solid rgba(148, 163, 184, 0.3);
  background: rgba(30, 41, 59, 0.85);
  color: #f8fafc;
  font-size: 12px;
  padding: 6px 8px;
  outline: none;
}

.ai-input:focus {
  border-color: #38bdf8;
}

.ai-send {
  border: none;
  border-radius: 8px;
  background: #0ea5e9;
  color: #ffffff;
  font-size: 12px;
  font-weight: 600;
  padding: 6px 12px;
  cursor: pointer;
}

.ai-send:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
</style>
