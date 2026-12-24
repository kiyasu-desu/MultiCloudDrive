<template>
  <section class="module-page">
    <div class="page-intro">
      <div>
        <h1 class="page-title">异构存储源管理</h1>
        <p class="page-subtitle">
          统一接入本地磁盘、S3/MinIO 与 WebDAV/OpenList 存储节点，敏感凭证采用 AES-256-GCM 密文落库。
        </p>
      </div>
      <el-tag type="info" effect="plain">路由已预留 · /api/v1/sources</el-tag>
    </div>

    <el-card shadow="never">
      <template #header>P0 阶段规划能力</template>
      <ul class="capability-list">
        <li>LOCAL / S3 / WEBDAV 三类适配器配置表单、优先级权重与脱敏列表展示</li>
        <li>一键连通性探活测试、总容量/已用容量采集与节点状态流转</li>
        <li>存量物理文件幂等扫描纳管（按 storage_source_id + object_key 去重跳过）</li>
      </ul>
    </el-card>
  </section>
</template>
