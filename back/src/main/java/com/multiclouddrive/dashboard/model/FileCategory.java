package com.multiclouddrive.dashboard.model;

/** 文件类型 7 大语义分类枚举（用于看板文件类型分布聚合） */
public enum FileCategory {
    /** 文档类（PDF、Office、纯文本、Markdown、CSV 等） */
    DOCUMENT("文档"),
    /** 图片类（位图、矢量图与常见设计源文件） */
    IMAGE("图片"),
    /** 视频类 */
    VIDEO("视频"),
    /** 音频类 */
    AUDIO("音频"),
    /** 压缩归档类 */
    ARCHIVE("压缩包"),
    /** 代码与配置类（源码、脚本、结构化文本等） */
    CODE("代码"),
    /** 其他未识别类型 */
    OTHER("其他");

    /** 分类中文展示标签 */
    private final String label;
    FileCategory(String label) {
        this.label = label;
    }

    /**
     * 获取分类中文展示标签
     *
     * @return 中文标签
     */
    public String getLabel() {
        return label;
    }
}
