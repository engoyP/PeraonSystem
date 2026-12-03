// ECharts on-demand setup + gray/blue theme.
import * as echarts from 'echarts/core'
import { BarChart, LineChart, PieChart, HeatmapChart, CustomChart } from 'echarts/charts'
import {
  GridComponent, TooltipComponent, LegendComponent, DatasetComponent,
  MarkLineComponent, VisualMapComponent, DataZoomComponent, TitleComponent
} from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'

echarts.use([BarChart, LineChart, PieChart, HeatmapChart, CustomChart, GridComponent, TooltipComponent,
  LegendComponent, DatasetComponent, MarkLineComponent, VisualMapComponent, DataZoomComponent, TitleComponent, CanvasRenderer])

export const palette = {
  brand: '#1F4FD8', brandSoft: '#C9D6F7', gray: '#98A2B3', grayDark: '#475467', grayLight: '#D0D5DD',
  line: '#E4E7EC', text: '#344054', muted: '#667085', success: '#2F7D4F', warning: '#B7791F', danger: '#C0392B'
}
export const seriesColors = [palette.brand, palette.gray, '#6C8EE8', palette.grayDark, palette.brandSoft, palette.grayLight]

export const THEME = 'peraon'
echarts.registerTheme(THEME, {
  color: seriesColors,
  backgroundColor: 'transparent',
  textStyle: { fontFamily: 'inherit', fontSize: 12, color: palette.text },
  categoryAxis: { axisLine: { lineStyle: { color: palette.line } }, axisTick: { show: false }, axisLabel: { color: palette.muted }, splitLine: { show: false } },
  valueAxis: { axisLine: { show: false }, axisTick: { show: false }, axisLabel: { color: palette.muted }, splitLine: { lineStyle: { color: '#F2F4F7' } } },
  timeAxis: { axisLine: { lineStyle: { color: palette.line } }, axisLabel: { color: palette.muted }, splitLine: { show: false } },
  legend: { textStyle: { color: palette.text }, itemWidth: 10, itemHeight: 10, icon: 'rect' },
  tooltip: { backgroundColor: '#fff', borderColor: palette.line, borderWidth: 1, textStyle: { color: palette.text, fontSize: 12 }, extraCssText: 'box-shadow:0 4px 12px rgba(16,24,40,.08);border-radius:6px;' },
  bar: { itemStyle: { borderRadius: [2, 2, 0, 0] } },
  line: { symbol: 'none', smooth: false, lineStyle: { width: 2 } }
})

/** Base option for cartesian charts; merge your own series/axes on top. */
export function baseGrid(extra = {}) {
  return { grid: { left: 8, right: 12, top: 24, bottom: 8, containLabel: true }, tooltip: { trigger: 'axis' }, ...extra }
}

export { echarts }
