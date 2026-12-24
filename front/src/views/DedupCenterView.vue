<template>
  <section class="module-page">
    <div class="page-intro">
      <div>
        <h1 class="page-title">重复文件查重清洗</h1>
        <p class="page-subtitle">
          跨存储源执行三级漏斗精确查重，识别冗余簇并支持安全移入回收站。
        </p>
      </div>
      <el-tag type="info" effect="plain">路由已预留 · /api/v1/dedup</el-tag>
    </div>

    <el-card shadow="never">
      <template #header>P0 阶段规划能力</template>
      <ul class="capability-list">
        <li>L1 文件大小分组（仅 ACTIVE 且 file_size &gt; 0）剔除唯一文件</li>
        <li>L2 分段快哈希懒计算（≤8KB 取全文与体积摘要，&gt;8KB 取首尾各 4KB 与体积摘要）</li>
        <li>L3 全量 SHA-256 精确核验与结果缓存复用，按不同 file_object 核算可释放空间</li>
        <li>冗余簇对比展示、智能推荐保留主版本与勾选批量清理（记录操作快照可撤回）</li>
      </ul>
    </el-card>
  </section>
</template>
