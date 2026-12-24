<template>
  <section class="module-page">
    <div class="page-intro">
      <div>
        <h1 class="page-title">回收站与操作快照</h1>
        <p class="page-subtitle">
          软删除隔离暂存、引用计数安全物理销毁，以及基于事务快照的一键回滚（Undo）。
        </p>
      </div>
      <el-tag type="info" effect="plain">路由已预留 · /api/v1/recycle · /api/v1/snapshots</el-tag>
    </div>

    <el-card shadow="never">
      <template #header>P0 阶段规划能力</template>
      <ul class="capability-list">
        <li>虚拟回收站文件浏览、重名校验还原（原父目录失效时还原至根目录 /）</li>
        <li>彻底销毁时扣减 file_object.ref_count，仅在引用归零时调用适配器物理删除</li>
        <li>按批次 UUID 展示 MOVE / RENAME / SOFT_DELETE / DEDUP_CLEAN 操作快照并支持一键撤销</li>
      </ul>
    </el-card>
  </section>
</template>
