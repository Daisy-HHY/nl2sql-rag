<template>
  <div class="chart-wrap">
    <div class="chart-head">
      <span class="chart-title">{{ recommendation.title || '规则推荐可视化图表' }}</span>
      <span v-if="truncated" class="chart-note">基于前 {{ previewLimit }} 行预览数据生成</span>
    </div>
    <div ref="chartEl" class="chart-canvas" />
  </div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts'
import type { ChartRecommendation } from '@/types/api'

const props = defineProps<{
  recommendation: ChartRecommendation
  rows: Record<string, string | number | null>[]
  truncated: boolean
  previewLimit: number
}>()

const chartEl = ref<HTMLDivElement | null>(null)
let instance: echarts.ECharts | null = null
let observer: ResizeObserver | null = null

function renderChart(): void {
  if (!chartEl.value || !props.recommendation.supported || !props.recommendation.xField) return
  if (!instance) {
    instance = echarts.init(chartEl.value)
  }

  const xKey = props.recommendation.xField
  const yKey = props.recommendation.yFields?.[0] ?? ''
  const xData = props.rows.map(r => String(r[xKey] ?? ''))
  const yData = props.rows.map(r => Number(r[yKey] ?? 0))
  const unit = props.recommendation.unit ?? ''

  const isLine = props.recommendation.chartType === 'line'
  const option: echarts.EChartsOption = {
    animationDuration: 360,
    grid: { top: 28, right: 20, bottom: 32, left: 48 },
    tooltip: {
      trigger: 'axis',
      backgroundColor: '#0F172A',
      borderWidth: 0,
      textStyle: { color: '#F8FAFC', fontSize: 12 },
      valueFormatter: value => `${String(value)}${unit}`
    },
    xAxis: {
      type: 'category',
      data: xData,
      axisLine: { lineStyle: { color: '#CBD5E1' } },
      axisLabel: { color: '#475569', fontSize: 12 }
    },
    yAxis: {
      type: 'value',
      scale: isLine,
      splitLine: { lineStyle: { color: '#E2E8F0', type: 'dashed' } },
      axisLabel: { color: '#64748B', fontSize: 11.5 }
    },
    series: [
      isLine
        ? {
            type: 'line',
            data: yData,
            smooth: false,
            symbol: 'circle',
            symbolSize: 8,
            lineStyle: { color: '#1D4ED8', width: 2.5 },
            itemStyle: { color: '#FFFFFF', borderColor: '#1D4ED8', borderWidth: 2.5 },
            areaStyle: {
              color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
                { offset: 0, color: 'rgba(29, 78, 216, 0.16)' },
                { offset: 1, color: 'rgba(29, 78, 216, 0.01)' }
              ])
            },
            label: { show: true, position: 'top', color: '#0F172A', fontWeight: 600, fontSize: 11.5 }
          }
        : {
            type: 'bar',
            data: yData.map((val, idx) => ({
              value: val,
              itemStyle: {
                color: idx === 0 ? '#1D4ED8' : '#93C5FD',
                borderRadius: [4, 4, 0, 0]
              }
            })),
            barMaxWidth: 44,
            label: { show: true, position: 'top', color: '#0F172A', fontWeight: 600, fontSize: 11.5 }
          }
    ]
  }

  instance.setOption(option, true)
}

onMounted(() => {
  renderChart()
  if (chartEl.value && typeof ResizeObserver !== 'undefined') {
    observer = new ResizeObserver(() => instance?.resize())
    observer.observe(chartEl.value)
  }
})

watch(
  () => [props.recommendation, props.rows],
  () => renderChart(),
  { deep: true }
)

onBeforeUnmount(() => {
  observer?.disconnect()
  instance?.dispose()
  instance = null
})
</script>

<style scoped>
.chart-wrap {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.chart-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}

.chart-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-secondary);
}

.chart-note {
  font-size: 11.5px;
  color: var(--amber);
  background: var(--amber-bg);
  border: 1px solid var(--amber-border);
  padding: 2px 8px;
  border-radius: 4px;
}

.chart-canvas {
  width: 100%;
  height: 256px;
}
</style>
