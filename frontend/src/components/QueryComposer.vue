<template>
  <div class="composer-card" :class="{ focused: isFocused }">
    <div class="composer-top">
      <div class="composer-kicker">
        <span class="kicker-dot" />
        <span>语义查数入口</span>
        <span class="kicker-sep">·</span>
        <span class="mono kicker-db">{{ databaseName }}（只读）</span>
      </div>
      <span class="mono kicker-guard">JSqlParser 4层校验 · LIMIT 200 · 5s 超时</span>
    </div>

    <div class="composer-input-row">
      <input
        v-model="draftQuestion"
        class="composer-input"
        type="text"
        placeholder="用自然语言输入查询问题，例如：统计各学院在读本科生人数，按人数从高到低排序…"
        @focus="isFocused = true"
        @blur="isFocused = false"
        @keyup.enter="handleSubmit"
      />
      <button
        type="button"
        class="composer-submit"
        :disabled="loading || !draftQuestion.trim()"
        @click="handleSubmit"
      >
        <span v-if="loading">解析中…</span>
        <span v-else>开始解析</span>
      </button>
    </div>

    <div class="composer-footer">
      <div class="chip-list">
        <span class="chip-prefix">快捷演示：</span>
        <button
          v-for="item in scenarios"
          :key="item.key"
          type="button"
          class="scenario-chip"
          :class="{ active: item.question === draftQuestion }"
          @click="pickScenario(item.question)"
        >
          {{ item.label }}
        </button>
      </div>
      <span class="mono snapshot-hint">快照：{{ snapshotVersion }}</span>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { PRESET_SCENARIOS } from '@/mock/demoData'

const props = defineProps<{
  modelValue: string
  databaseName: string
  snapshotVersion: string
  loading: boolean
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: string): void
  (e: 'submit', question: string): void
}>()

const scenarios = PRESET_SCENARIOS
const draftQuestion = ref(props.modelValue)
const isFocused = ref(false)

watch(
  () => props.modelValue,
  val => {
    draftQuestion.value = val
  }
)

watch(draftQuestion, val => {
  emit('update:modelValue', val)
})

function handleSubmit(): void {
  if (!draftQuestion.value.trim() || props.loading) return
  emit('submit', draftQuestion.value.trim())
}

function pickScenario(question: string): void {
  draftQuestion.value = question
  emit('submit', question)
}
</script>

<style scoped>
.composer-card {
  background: var(--bg-surface);
  border: 1px solid var(--border-strong);
  border-radius: 14px;
  padding: 14px 16px 12px;
  box-shadow: 0 8px 26px rgba(15, 23, 42, 0.05);
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}

.composer-card.focused {
  border-color: var(--accent);
  box-shadow: 0 0 0 3px rgba(29, 78, 216, 0.12), 0 10px 28px rgba(15, 23, 42, 0.06);
}

.composer-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 8px;
}

.composer-kicker {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-secondary);
}

.kicker-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--emerald);
  box-shadow: 0 0 0 3px var(--emerald-bg);
}

.kicker-sep {
  color: var(--border-strong);
}

.kicker-db {
  color: var(--accent);
  font-weight: 600;
}

.kicker-guard {
  font-size: 11px;
  color: var(--ink-muted);
  background: var(--bg-subtle);
  padding: 2px 8px;
  border-radius: 999px;
}

.composer-input-row {
  display: flex;
  align-items: center;
  gap: 10px;
  background: var(--bg-canvas);
  border: 1px solid var(--border);
  border-radius: 10px;
  padding: 6px 6px 6px 14px;
}

.composer-input {
  flex: 1;
  border: none;
  background: transparent;
  font-size: 14.5px;
  color: var(--ink-primary);
  font-family: inherit;
  outline: none;
  min-width: 0;
}

.composer-input::placeholder {
  color: var(--ink-muted);
}

.composer-submit {
  background: var(--accent);
  color: #ffffff;
  border: none;
  border-radius: 8px;
  padding: 9px 18px;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: background 0.14s ease, transform 0.1s ease;
}

.composer-submit:hover:not(:disabled) {
  background: var(--accent-hover);
}

.composer-submit:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.composer-footer {
  margin-top: 11px;
  padding-top: 10px;
  border-top: 1px dashed var(--border);
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.chip-list {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.chip-prefix {
  font-size: 12px;
  color: var(--ink-muted);
}

.scenario-chip {
  border: 1px solid var(--border);
  background: var(--bg-canvas);
  color: var(--ink-secondary);
  padding: 4px 11px;
  border-radius: 999px;
  font-size: 12px;
  font-family: inherit;
  cursor: pointer;
  transition: all 0.14s ease;
}

.scenario-chip:hover {
  border-color: var(--accent-border);
  color: var(--accent);
  background: var(--accent-soft);
}

.scenario-chip.active {
  background: var(--ink-primary);
  color: #ffffff;
  border-color: var(--ink-primary);
}

.snapshot-hint {
  font-size: 11.5px;
  color: var(--ink-muted);
}
</style>
