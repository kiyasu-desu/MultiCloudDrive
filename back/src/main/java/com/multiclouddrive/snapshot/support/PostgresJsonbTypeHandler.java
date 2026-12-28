package com.multiclouddrive.snapshot.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Objects;

/**
 * 面向 PostgreSQL {@code jsonb} 列的泛型 MyBatis {@link BaseTypeHandler}
 * <br>
 * 使用标准 JDBC {@link Types#OTHER} 绑定序列化 JSON 字符串，避免在编译期强耦合 {@code runtime} 范围的驱动类
 *
 * @param <T> 目标 Java 对象类型
 */
public class PostgresJsonbTypeHandler<T> extends BaseTypeHandler<T> {

    /**
     * 共享线程安全 JSON 序列化器
     */
    private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder()
        .addModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();

    /**
     * 反序列化目标类型
     */
    private final Class<T> targetType;

    /**
     * 构造指定目标类型的 PostgreSQL {@code jsonb} 处理器
     *
     * @param targetType 目标 Java 类，不可为空
     */
    public PostgresJsonbTypeHandler(Class<T> targetType) {
        this.targetType = Objects.requireNonNull(targetType, "targetType must not be null");
    }

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, T parameter, JdbcType jdbcType) throws SQLException {
        try {
            String json = OBJECT_MAPPER.writeValueAsString(parameter);
            ps.setObject(i, json, Types.OTHER);
        } catch (JsonProcessingException ex) {
            throw new SQLException("序列化 JSONB 参数失败: " + targetType.getSimpleName(), ex);
        }
    }

    @Override
    public T getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return parseJson(rs.getString(columnName));
    }

    @Override
    public T getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return parseJson(rs.getString(columnIndex));
    }

    @Override
    public T getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return parseJson(cs.getString(columnIndex));
    }

    private T parseJson(String rawJson) throws SQLException {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            return OBJECT_MAPPER.readValue(rawJson, targetType);
        } catch (JsonProcessingException ex) {
            throw new SQLException("反序列化 JSONB 字段失败: " + targetType.getSimpleName(), ex);
        }
    }
}
