package com.multiclouddrive.recycle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 虚拟回收站三阶段彻底物理销毁、引用计数校验、容量回退与清空回收站 PostgreSQL 集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RecyclePurgeIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "recycle-prg-it-";

    /**
     * 软删除 REST 接口路径
     */
    private static final String SOFT_DELETE_API = "/api/v1/recycle/soft-delete";

    /**
     * 模拟 MVC 请求执行器
     */
    @Autowired
    private MockMvc mockMvc;

    /**
     * JSON 序列化与解析器
     */
    @Autowired
    private ObjectMapper objectMapper;

    /**
     * PostgreSQL 查询与清理工具
     */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 虚拟节点表 Mapper
     */
    @Autowired
    private VirtualNodeMapper virtualNodeMapper;

    /**
     * 物理文件对象表 Mapper
     */
    @Autowired
    private FileObjectMapper fileObjectMapper;

    /**
     * 存储源表 Mapper
     */
    @Autowired
    private StorageSourceMapper storageSourceMapper;

    /**
     * 用例执行前清理残留测试数据
     */
    @BeforeEach
    void setUp() {
        cleanUpTestData();
    }

    /**
     * 用例执行后按外键顺序清理测试数据
     */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /**
     * 验证销毁链路全部 Mapper 操作：顶层回收 ID、子树对象预发现、锁行、解绑销毁、引用归零删行与非负容量回退
     *
     * @param tempDir JUnit 临时本地目录
     * @throws Exception MockMvc 或文件 IO 异常
     */
    @Test
    void shouldSupportPurgeMapperOperationsRefCountAndUsedBytesRollback(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("a.txt"), "01234567890123456789", StandardCharsets.UTF_8);
        long sourceId = createLocalSource(TEST_PREFIX + "mapper-src", tempDir);
        long dirId = createDirectory(0L, TEST_PREFIX + "dir");
        scanInto(sourceId, dirId, 1);

        long fileNodeId = findActiveNodeId(dirId, "a.txt");
        long fileObjectId = virtualNodeMapper.selectById(fileNodeId).getFileObjectId();
        jdbcTemplate.update("UPDATE file_object SET ref_count = 2 WHERE id = ?", fileObjectId);
        jdbcTemplate.update("UPDATE storage_source SET used_bytes = 50 WHERE id = ?", sourceId);
        softDelete(List.of(dirId));

        assertThat(virtualNodeMapper.selectTopLevelRecycledIds()).contains(dirId);
        assertThat(virtualNodeMapper.selectRecycledSubtreeFileObjectIds(List.of(dirId))).containsExactly(fileObjectId);
        assertThat(fileObjectMapper.selectStorageSourceIdsByFileObjectIds(List.of(fileObjectId)))
            .containsExactly(sourceId);
        assertThat(storageSourceMapper.selectByIdsForUpdate(List.of(sourceId))).hasSize(1);
        assertThat(fileObjectMapper.selectByIdsForUpdate(List.of(fileObjectId))).hasSize(1);

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        assertThat(virtualNodeMapper.markPurged(fileNodeId, now)).isEqualTo(1);
        VirtualNode purged = virtualNodeMapper.selectById(fileNodeId);
        assertThat(purged.getStatus()).isEqualTo(VirtualNodeStatus.PURGED);
        assertThat(purged.getFileObjectId()).isNull();
        assertThat(virtualNodeMapper.markPurged(fileNodeId, now)).isZero();

        assertThat(fileObjectMapper.countNonPurgedVirtualNodes(fileObjectId)).isZero();
        assertThat(fileObjectMapper.decrementRefCount(fileObjectId, 1, now)).isEqualTo(1);
        assertThat(fileObjectMapper.selectById(fileObjectId).getRefCount()).isEqualTo(1);
        assertThat(fileObjectMapper.deleteIfZeroRefCount(fileObjectId)).isZero();

        assertThat(fileObjectMapper.decrementRefCount(fileObjectId, 1, now)).isEqualTo(1);
        assertThat(fileObjectMapper.deleteIfZeroRefCount(fileObjectId)).isEqualTo(1);
        assertThat(fileObjectMapper.selectById(fileObjectId)).isNull();

        assertThat(storageSourceMapper.decrementUsedBytes(sourceId, 20L, now)).isEqualTo(1);
        assertThat(storageSourceMapper.selectById(sourceId).getUsedBytes()).isEqualTo(30L);
        assertThat(storageSourceMapper.decrementUsedBytes(sourceId, 100L, now)).isEqualTo(1);
        assertThat(storageSourceMapper.selectById(sourceId).getUsedBytes()).isZero();
    }

    private void softDelete(List<Long> nodeIds) throws Exception {
        mockMvc.perform(post(SOFT_DELETE_API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", nodeIds))))
            .andExpect(status().isOk());
    }

    private void scanInto(long sourceId, long targetParentId, int expectedImported) throws Exception {
        mockMvc.perform(post("/api/v1/sources/{id}/scan", sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetParentId", targetParentId))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.importedFiles").value(expectedImported));
    }

    private long createDirectory(long parentId, String name) throws Exception {
        String resp = mockMvc.perform(post("/api/v1/vfs/mkdir")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("parentId", parentId, "name", name))))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(resp).path("data").path("id").asLong();
    }

    private long createLocalSource(String name, Path dir) throws Exception {
        String resp = mockMvc.perform(post("/api/v1/sources")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", name, "sourceType", "LOCAL", "basePath", dir.toString(), "priorityWeight", 50
                ))))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(resp).path("data").path("id").asLong();
    }

    private long findActiveNodeId(long parentId, String name) {
        Long id = jdbcTemplate.queryForObject(
            "SELECT id FROM virtual_node WHERE parent_id = ? AND name = ? AND status = 'ACTIVE'",
            Long.class, parentId, name
        );
        return id != null ? id : -1L;
    }

    private void cleanUpTestData() {
        jdbcTemplate.update(
            "DELETE FROM virtual_node WHERE file_object_id IN ("
                + "SELECT id FROM file_object WHERE storage_source_id IN ("
                + "SELECT id FROM storage_source WHERE name LIKE ?))",
            TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM virtual_node WHERE logical_path LIKE ?", "/" + TEST_PREFIX + "%");
        jdbcTemplate.update(
            "DELETE FROM file_object WHERE storage_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM storage_source WHERE name LIKE ?", TEST_PREFIX + "%");
    }
}
