/**
 * 重复文件治理模块（{@code /api/v1/dedup}）：负责三级漏斗精确查重、冗余簇聚合与安全清洗。
 *
 * <p>后续阶段可在此扩展 SimHash / pHash 近似去重及 {@code /api/v1/ai/**} 智能归档与混合检索能力。
 */
package com.multiclouddrive.dedup;
