import * as echarts from 'echarts/core'
import {BarChart, LineChart, PieChart} from 'echarts/charts'
import {
  GridComponent,
  LegendComponent,
  MarkLineComponent,
  TooltipComponent
} from 'echarts/components'
import {CanvasRenderer} from 'echarts/renderers'
import type {ComposeOption, EChartsType} from 'echarts/core'
import type {BarSeriesOption, LineSeriesOption, PieSeriesOption} from 'echarts/charts'
import type {
  GridComponentOption,
  LegendComponentOption,
  MarkLineComponentOption,
  TooltipComponentOption
} from 'echarts/components'

echarts.use([
  BarChart,
  PieChart,
  LineChart,
  TooltipComponent,
  LegendComponent,
  GridComponent,
  MarkLineComponent,
  CanvasRenderer
])

/**
 * 看板按需注册后的 ECharts 配置类型（仅包含已注册的图表与组件）
 */
export type DashboardChartOption = ComposeOption<
  | BarSeriesOption
  | PieSeriesOption
  | LineSeriesOption
  | TooltipComponentOption
  | LegendComponentOption
  | GridComponentOption
  | MarkLineComponentOption
>

/**
 * ECharts 实例类型别名
 */
export type EChartsInstance = EChartsType

export {echarts}
