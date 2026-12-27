package com.multiclouddrive.common.exception;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

import java.sql.SQLException;

/**
 * 数据库异常 SQLState 提取与约束冲突分类工具类
 */
public final class SqlStateUtils {

    /**
     * PostgreSQL 唯一性约束冲突 SQLState
     */
    public static final String SQL_STATE_UNIQUE_VIOLATION = "23505";

    /**
     * PostgreSQL 外键约束冲突 SQLState
     */
    public static final String SQL_STATE_FOREIGN_KEY_VIOLATION = "23503";

    /**
     * PostgreSQL 非空约束冲突 SQLState
     */
    public static final String SQL_STATE_NOT_NULL_VIOLATION = "23502";

    /**
     * PostgreSQL CHECK 约束冲突 SQLState
     */
    public static final String SQL_STATE_CHECK_VIOLATION = "23514";

    /**
     * PostgreSQL 字符串超长截断 SQLState
     */
    public static final String SQL_STATE_STRING_TRUNCATION = "22001";

    /**
     * 提取 SQLState 时允许遍历的异常因果链最大深度
     */
    private static final int MAX_CAUSE_DEPTH = 16;

    /**
     * 工具类禁止实例化
     */
    private SqlStateUtils() {
    }

    /**
     * 沿异常因果链提取首个非空白的 {@link SQLException#getSQLState()}
     *
     * @param ex 异常对象
     * @return 提取到的 SQLState，未找到时返回 {@code null}
     */
    public static String extractSqlState(Throwable ex) {
        Throwable current = ex;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (current instanceof SQLException sqlException) {
                String sqlState = sqlException.getSQLState();
                if (sqlState != null && !sqlState.isBlank()) {
                    return sqlState;
                }
            }
            Throwable cause = current.getCause();
            if (cause == current) {
                break;
            }
            current = cause;
        }
        return null;
    }

    /**
     * 判断数据库完整性异常是否为唯一性约束冲突
     *
     * @param ex 数据库完整性异常
     * @return 属于唯一性约束冲突返回 {@code true}，否则返回 {@code false}
     */
    public static boolean isUniqueViolation(DataIntegrityViolationException ex) {
        return ex instanceof DuplicateKeyException
                || SQL_STATE_UNIQUE_VIOLATION.equals(extractSqlState(ex));
    }

    /**
     * 判断数据库完整性异常是否为外键约束冲突
     *
     * @param ex 数据库完整性异常
     * @return 属于外键约束冲突返回 {@code true}，否则返回 {@code false}
     */
    public static boolean isForeignKeyViolation(DataIntegrityViolationException ex) {
        return SQL_STATE_FOREIGN_KEY_VIOLATION.equals(extractSqlState(ex));
    }

    /**
     * 判断数据库完整性异常是否应映射为 409 Conflict（唯一性或外键冲突）
     *
     * @param ex       数据库完整性异常
     * @param sqlState 已提取的 SQLState（允许为 {@code null}）
     * @return 属于 409 冲突返回 {@code true}，否则返回 {@code false}
     */
    public static boolean isConflictViolation(DataIntegrityViolationException ex, String sqlState) {
        return ex instanceof DuplicateKeyException
                || SQL_STATE_UNIQUE_VIOLATION.equals(sqlState)
                || SQL_STATE_FOREIGN_KEY_VIOLATION.equals(sqlState);
    }

    /**
     * 判断 SQLState 是否表示字段级数据约束非法（非空、CHECK 或超长）
     *
     * @param sqlState 已提取的 SQLState（允许为 {@code null}）
     * @return 属于 400 数据约束非法返回 {@code true}，否则返回 {@code false}
     */
    public static boolean isInvalidDataViolation(String sqlState) {
        return SQL_STATE_NOT_NULL_VIOLATION.equals(sqlState)
                || SQL_STATE_CHECK_VIOLATION.equals(sqlState)
                || SQL_STATE_STRING_TRUNCATION.equals(sqlState);
    }
}
