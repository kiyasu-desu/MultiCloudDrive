<template>
  <section class="module-page">
    <div class="page-intro">
      <div>
        <h1 class="page-title">VFS 统一文件工作台</h1>
        <p class="page-subtitle">
          逻辑虚拟目录树与底层物理存储解耦，支持智能选盘上传、逻辑移动重命名与在线流式预览。
        </p>
      </div>
      <el-tag type="info" effect="plain">路由已预留 · /api/v1/vfs</el-tag>
    </div>

    <el-card shadow="never">
      <template #header>P0 阶段规划能力</template>
      <ul class="capability-list">
        <li>统一逻辑目录树浏览、新建目录与面包屑路径导航（parent_id = 0 为根目录）</li>
        <li>基于节点健康度、剩余容量与人工权重的智能路由上传（含失败物理对象补偿删除）</li>
        <li>逻辑移动与重命名防成环校验，支持同事务级联更新后代 logical_path</li>
        <li>基于 HTTP Range（206 Partial Content）的 PDF、图片、代码文本与音视频在线流式预览</li>
      </ul>
    </el-card>
  </section>
</template>
