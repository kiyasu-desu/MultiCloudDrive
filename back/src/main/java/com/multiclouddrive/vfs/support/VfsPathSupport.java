package com.multiclouddrive.vfs.support;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;

/**
 * 逻辑虚拟目录树节点名称、标识与路径校验工具类
 */
public final class VfsPathSupport {

    /**
     * 逻辑根目录父节点 ID
     */
    public static final long ROOT_PARENT_ID = 0L;

    /**
     * 合法虚拟节点主键 ID 最小值
     */
    public static final long MIN_VALID_ID = 1L;

    /**
     * 逻辑根目录路径
     */
    public static final String ROOT_PATH = "/";

    /**
     * 虚拟节点名称最大字符长度（与数据库 {@code VARCHAR(255)} 对齐）
     */
    public static final int MAX_NODE_NAME_LENGTH = 255;

    /**
     * 完整逻辑虚拟路径最大字符长度（与数据库 {@code VARCHAR(2048)} 对齐）
     */
    public static final int MAX_LOGICAL_PATH_LENGTH = 2048;

    /**
     * 正斜杠路径分隔符
     */
    private static final char SLASH_CHAR = '/';

    /**
     * 反斜杠路径分隔符
     */
    private static final char BACKSLASH_CHAR = '\\';

    /**
     * NUL 空字符
     */
    private static final char NUL_CHAR = '\0';

    /**
     * 连续正斜杠非法路径片段
     */
    private static final String DOUBLE_SLASH = "//";

    /**
     * 当前目录保留名称
     */
    private static final String CURRENT_DIR_NAME = ".";

    /**
     * 上级目录保留名称
     */
    private static final String PARENT_DIR_NAME = "..";

    /**
     * 工具类私有构造器，禁止实例化
     */
    private VfsPathSupport() {
    }

    /**
     * 校验并规范化虚拟节点名称，拒绝空白、控制字符、保留段、路径分隔符与超长输入
     *
     * @param rawName 原始节点名称
     * @return 去除首尾空白后的合法节点名称
     * @throws BusinessException 节点名称不合法时抛出（错误码 {@link ErrorCode#BAD_REQUEST}）
     */
    public static String normalizeAndValidateName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "节点名称不能为空");
        }
        // 先于 strip() 校验控制字符，避免首尾制表符、换行符或 NUL 被静默吞掉
        for (int i = 0; i < rawName.length(); i++) {
            char ch = rawName.charAt(i);
            if (ch == NUL_CHAR || Character.isISOControl(ch)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "节点名称不能包含控制字符");
            }
        }
        String stripped = rawName.strip();
        if (stripped.length() > MAX_NODE_NAME_LENGTH) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "节点名称长度不能超过 255 个字符");
        }
        if (CURRENT_DIR_NAME.equals(stripped) || PARENT_DIR_NAME.equals(stripped)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "节点名称不能为 . 或 ..");
        }
        if (stripped.indexOf(SLASH_CHAR) >= 0 || stripped.indexOf(BACKSLASH_CHAR) >= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "节点名称不能包含路径分隔符 / 或 \\");
        }
        return stripped;
    }

    /**
     * 将父目录逻辑路径与子节点名称安全拼接为完整逻辑路径
     *
     * @param parentPath 父目录完整逻辑路径（须以 {@code /} 开头）
     * @param childName  子节点名称
     * @return 拼接后的完整逻辑路径
     * @throws BusinessException 父路径非法、子节点名称非法或拼接后超过 2048 字符时抛出
     */
    public static String joinLogicalPath(String parentPath, String childName) {
        if (parentPath == null || parentPath.isBlank() || !parentPath.startsWith(ROOT_PATH)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "父目录逻辑路径非法");
        }
        if (parentPath.indexOf(BACKSLASH_CHAR) >= 0 || parentPath.contains(DOUBLE_SLASH)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "父目录逻辑路径非法");
        }
        for (int i = 0; i < parentPath.length(); i++) {
            char ch = parentPath.charAt(i);
            if (ch == NUL_CHAR || Character.isISOControl(ch)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "父目录逻辑路径非法");
            }
        }
        String normalizedParent = parentPath.length() > 1 && parentPath.endsWith(ROOT_PATH)
            ? parentPath.substring(0, parentPath.length() - 1)
            : parentPath;
        String validChildName = normalizeAndValidateName(childName);
        String joined = ROOT_PATH.equals(normalizedParent)
            ? ROOT_PATH + validChildName
            : normalizedParent + ROOT_PATH + validChildName;
        if (joined.length() > MAX_LOGICAL_PATH_LENGTH) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "逻辑路径长度不能超过 2048 个字符");
        }
        return joined;
    }

    /**
     * 校验父目录节点 ID 是否合法（允许 {@code 0} 表示逻辑根目录）
     *
     * @param parentId 父目录节点 ID
     * @throws BusinessException {@code parentId} 为空或小于 0 时抛出
     */
    public static void validateParentId(Long parentId) {
        if (parentId == null || parentId < ROOT_PARENT_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "父目录 ID 不能小于 0");
        }
    }

    /**
     * 校验普通虚拟节点 ID 是否合法（必须大于或等于 1）
     *
     * @param nodeId 虚拟节点主键 ID
     * @throws BusinessException {@code nodeId} 为空或小于 1 时抛出
     */
    public static void validateNodeId(Long nodeId) {
        if (nodeId == null || nodeId < MIN_VALID_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "虚拟节点 ID 非法");
        }
    }

}
