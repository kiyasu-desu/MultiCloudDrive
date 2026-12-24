<script setup lang="ts">
import { useAppStore } from '@/stores/app'

const appStore = useAppStore()
</script>

<template>
  <section class="module-page">
    <div class="page-intro">
      <div>
        <h1 class="page-title">多云全景监控看板</h1>
        <p class="page-subtitle">
          聚合展示各存储源容量水位、连通性健康趋势、文件类型分布与去重释放空间统计。
        </p>
      </div>
      <el-tag type="info" effect="plain">模块骨架已就绪</el-tag>
    </div>

    <div class="card-grid">
      <el-card shadow="never">
        <div class="kpi-label">后端服务状态</div>
        <div class="kpi-value">
          {{ appStore.health ? `${appStore.health.status} / DB ${appStore.health.database}` : '待连接' }}
        </div>
        <div class="kpi-hint">
          {{ appStore.health ? `${appStore.health.service} ${appStore.health.version}` : (appStore.lastProbeError || '请点击右上角刷新探测') }}
        </div>
      </el-card>
      <el-card shadow="never">
        <div class="kpi-label">已接入存储源</div>
        <div class="kpi-value">--</div>
        <div class="kpi-hint">待接入 Local / S3 / WebDAV 统计接口</div>
      </el-card>
      <el-card shadow="never">
        <div class="kpi-label">已纳管文件总量</div>
        <div class="kpi-value">--</div>
        <div class="kpi-hint">待接入 /api/v1/dashboard/overview</div>
      </el-card>
      <el-card shadow="never">
        <div class="kpi-label">去重累计释放空间</div>
        <div class="kpi-value">--</div>
        <div class="kpi-hint">待接入三级漏斗查重统计数据</div>
      </el-card>
    </div>

    <el-card shadow="never">
      <template #header>P0 阶段规划能力</template>
      <ul class="capability-list">
        <li>ECharts 存储源容量使用水位柱状图与占比视图</li>
        <li>存储源周期性健康探活状态与响应延迟趋势折线图（基于 storage_health_log）</li>
        <li>全平台文件类型分布旭日/环形图与重复文件治理收益卡片</li>
      </ul>
    </el-card>
  </section>
</template>
