package com.multiclouddrive.snapshot.support;

import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link PostgresJsonbTypeHandler} 与 {@link NodeStateSnapshot} 单元测试
 */
class PostgresJsonbTypeHandlerTest {

    /**
     * 测试用时间戳常量
     */
    private static final Instant SAMPLE_TIME = Instant.parse("2026-12-28T11:30:45Z");

    /**
     * 测试用 {@code NodeStateSnapshot} 类型处理器实例
     */
    private final PostgresJsonbTypeHandler<NodeStateSnapshot> handler =
        new PostgresJsonbTypeHandler<>(NodeStateSnapshot.class);

    /**
     * 验证构造器拒绝空目标类型
     */
    @Test
    void shouldRejectNullTargetType() {
        assertThatThrownBy(() -> new PostgresJsonbTypeHandler<>(null))
            .isInstanceOf(NullPointerException.class);
    }

    /**
     * 验证写入时使用 {@link Types#OTHER} 绑定 JSON 字符串且时间字段输出 ISO-8601 格式
     *
     * @throws SQLException 模拟 PreparedStatement 异常
     */
    @Test
    void shouldBindSerializedJsonWithTypesOtherAndIsoTimestamp() throws SQLException {
        PreparedStatement ps = mock(PreparedStatement.class);
        NodeStateSnapshot snapshot = new NodeStateSnapshot(
            VirtualNodeType.FILE,
            2L,
            "report.pdf",
            "/docs/report.pdf",
            VirtualNodeStatus.RECYCLED,
            2L,
            SAMPLE_TIME
        );

        handler.setNonNullParameter(ps, 3, snapshot, null);

        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(ps).setObject(eq(3), jsonCaptor.capture(), eq(Types.OTHER));
        String json = jsonCaptor.getValue();
        assertThat(json)
            .contains("\"nodeType\":\"FILE\"")
            .contains("\"parentId\":2")
            .contains("\"name\":\"report.pdf\"")
            .contains("\"logicalPath\":\"/docs/report.pdf\"")
            .contains("\"status\":\"RECYCLED\"")
            .contains("\"originalParentId\":2")
            .contains("\"deletedAt\":\"2026-12-28T11:30:45Z\"");
    }

    /**
     * 验证三种 {@code getNullableResult} 重载均能正确反序列化并前向兼容未知字段
     *
     * @throws SQLException 模拟 JDBC 读取异常
     */
    @Test
    void shouldDeserializeJsonFromAllResultOverloadsAndIgnoreUnknownFields() throws SQLException {
        String rawJson = """
            {
              "nodeType": "DIR",
              "parentId": 0,
              "name": "docs",
              "logicalPath": "/docs",
              "status": "ACTIVE",
              "originalParentId": null,
              "deletedAt": null,
              "futureField": "ignored"
            }
            """;
        NodeStateSnapshot expected = new NodeStateSnapshot(
            VirtualNodeType.DIR, 0L, "docs", "/docs", VirtualNodeStatus.ACTIVE, null, null
        );

        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("before_state")).thenReturn(rawJson);
        when(rs.getString(5)).thenReturn(rawJson);
        CallableStatement cs = mock(CallableStatement.class);
        when(cs.getString(6)).thenReturn(rawJson);

        assertThat(handler.getNullableResult(rs, "before_state")).isEqualTo(expected);
        assertThat(handler.getNullableResult(rs, 5)).isEqualTo(expected);
        assertThat(handler.getNullableResult(cs, 6)).isEqualTo(expected);
    }

    /**
     * 验证 {@code null} 与空白 JSON 安全返回 {@code null}，非法 JSON 抛出 {@link SQLException}
     *
     * @throws SQLException 模拟 JDBC 读取异常
     */
    @Test
    void shouldHandleNullBlankAndMalformedJson() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("empty_col")).thenReturn(null);
        when(rs.getString("blank_col")).thenReturn("   ");
        when(rs.getString("bad_col")).thenReturn("{not-valid-json");

        assertThat(handler.getNullableResult(rs, "empty_col")).isNull();
        assertThat(handler.getNullableResult(rs, "blank_col")).isNull();
        assertThatThrownBy(() -> handler.getNullableResult(rs, "bad_col"))
            .isInstanceOf(SQLException.class);
    }

    /**
     * 验证 {@link NodeStateSnapshot#from(VirtualNode)} 完整映射与空参数保护
     */
    @Test
    void shouldMapNodeStateSnapshotFromVirtualNode() {
        VirtualNode node = new VirtualNode();
        node.setId(9L);
        node.setParentId(3L);
        node.setNodeType(VirtualNodeType.FILE);
        node.setName("notes.md");
        node.setLogicalPath("/docs/notes.md");
        node.setStatus(VirtualNodeStatus.RECYCLED);
        node.setOriginalParentId(3L);
        node.setDeletedAt(SAMPLE_TIME);

        NodeStateSnapshot snapshot = NodeStateSnapshot.from(node);
        assertThat(snapshot).isEqualTo(new NodeStateSnapshot(
            VirtualNodeType.FILE,
            3L,
            "notes.md",
            "/docs/notes.md",
            VirtualNodeStatus.RECYCLED,
            3L,
            SAMPLE_TIME
        ));

        assertThatThrownBy(() -> NodeStateSnapshot.from(null))
            .isInstanceOf(NullPointerException.class);
    }
}
