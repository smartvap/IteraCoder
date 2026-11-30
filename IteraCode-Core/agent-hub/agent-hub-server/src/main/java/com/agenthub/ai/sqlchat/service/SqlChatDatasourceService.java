package com.agenthub.ai.sqlchat.service;

import com.agenthub.ai.base.common.ErrorCode;
import com.agenthub.ai.base.exception.BusinessException;
import com.agenthub.ai.sqlchat.dto.SqlChatDatasourceDTO;
import com.agenthub.ai.sqlchat.entity.SqlChatDatasource;
import com.agenthub.ai.sqlchat.mapper.SqlChatDatasourceMapper;
import com.agenthub.ai.sqlchat.vo.SqlChatDatasourceVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ChatSQL 数据源管理服务。
 *
 * <p>职责：增删改查 + 连通性测试 + 实体到 VO 的脱敏转换（密码永不外泄）。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@Service
public class SqlChatDatasourceService {

    /** 允许的数据源类型（与前端 SqlChatApi.ts 的 DATASOURCE_TYPES 保持一致） */
    private static final Set<String> SUPPORTED_TYPES = Set.of(
            "MYSQL", "OCEANBASE", "ORACLE", "POSTGRESQL", "SQLSERVER", "DM", "KINGBASE"
    );

    private final SqlChatDatasourceMapper mapper;
    private final SqlChatCryptoService cryptoService;
    private final SqlChatJdbcService jdbcService;
    private final SqlChatDsRegistrySync registrySync;

    public SqlChatDatasourceService(SqlChatDatasourceMapper mapper,
                                    SqlChatCryptoService cryptoService,
                                    SqlChatJdbcService jdbcService,
                                    SqlChatDsRegistrySync registrySync) {
        this.mapper = mapper;
        this.cryptoService = cryptoService;
        this.jdbcService = jdbcService;
        this.registrySync = registrySync;
    }

    // ==================== 查询 ====================

    /**
     * 列出全部数据源（按创建时间倒序）。
     */
    public List<SqlChatDatasourceVO> list() {
        LambdaQueryWrapper<SqlChatDatasource> q = Wrappers.<SqlChatDatasource>lambdaQuery()
                .orderByDesc(SqlChatDatasource::getId);
        return mapper.selectList(q).stream().map(this::toVO).toList();
    }

    /**
     * 按 id 取实体，不存在则抛业务异常。
     */
    public SqlChatDatasource requireById(Long id) {
        if (id == null) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "数据源 id 不能为空");
        }
        SqlChatDatasource ds = mapper.selectById(id);
        if (ds == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "数据源不存在: id=" + id);
        }
        return ds;
    }

    // ==================== 写入 ====================

    /**
     * 新增数据源。
     */
    @Transactional(rollbackFor = Exception.class)
    public SqlChatDatasourceVO create(SqlChatDatasourceDTO dto) {
        validate(dto, true);
        ensureNameUnique(dto.getName(), null);

        SqlChatDatasource entity = new SqlChatDatasource();
        applyDto(entity, dto);
        entity.setPasswordCipher(cryptoService.encrypt(dto.getPassword()));
        Date now = new Date();
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        mapper.insert(entity);
        // 同步到治理层注册表，让「数据源与智能体」页也能看到（best-effort，失败不阻断）
        registrySync.sync(entity);
        log.info("ChatSQL 新增数据源: id={}, name={}", entity.getId(), entity.getName());
        return toVO(entity);
    }

    /**
     * 修改数据源。
     *
     * <p>密码留空表示不修改；改动后立即丢弃旧的连接池与表结构缓存，下次访问重建。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public SqlChatDatasourceVO update(Long id, SqlChatDatasourceDTO dto) {
        SqlChatDatasource entity = requireById(id);
        validate(dto, false);
        if (dto.getName() != null && !dto.getName().isBlank()) {
            ensureNameUnique(dto.getName(), id);
        }
        applyDto(entity, dto);
        if (dto.getPassword() != null && !dto.getPassword().isEmpty()) {
            entity.setPasswordCipher(cryptoService.encrypt(dto.getPassword()));
        }
        entity.setUpdateTime(new Date());
        mapper.updateById(entity);
        jdbcService.evict(id);
        registrySync.sync(entity);
        log.info("ChatSQL 修改数据源: id={}", id);
        return toVO(entity);
    }

    /**
     * 删除数据源，并回收连接池。
     */
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        SqlChatDatasource entity = requireById(id);
        mapper.deleteById(id);
        jdbcService.evict(id);
        // 治理层登记行一起隐藏，避免「数据源与智能体」页留下指向已删数据源的死条目
        registrySync.disable(entity);
        log.info("ChatSQL 删除数据源: id={}", id);
    }

    // ==================== 连通性 ====================

    /**
     * 测试连通性。
     *
     * @return {@code {ok, message, latencyMs}}，与前端 DatasourceTestResult 对齐
     */
    public Map<String, Object> test(Long id) {
        SqlChatDatasource ds = requireById(id);
        Map<String, Object> result = new LinkedHashMap<>();
        long start = System.currentTimeMillis();
        try {
            long latency = jdbcService.testConnection(ds);
            result.put("ok", true);
            result.put("message", "连接成功");
            result.put("latencyMs", latency);
        } catch (Exception e) {
            result.put("ok", false);
            result.put("message", e.getMessage() == null ? "连接失败" : e.getMessage());
            result.put("latencyMs", System.currentTimeMillis() - start);
        }
        return result;
    }

    // ==================== 内部工具 ====================

    /**
     * 校验请求参数。
     *
     * @param requirePassword 新增场景要求密码必填
     */
    private void validate(SqlChatDatasourceDTO dto, boolean requirePassword) {
        if (dto == null) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "请求体不能为空");
        }
        if (isBlank(dto.getName())) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "名称不能为空");
        }
        String type = dto.getType() == null ? "" : dto.getType().toUpperCase(Locale.ROOT);
        if (!SUPPORTED_TYPES.contains(type)) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "不支持的数据源类型: " + dto.getType());
        }
        if (isBlank(dto.getHost())) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "主机不能为空");
        }
        if (dto.getPort() == null || dto.getPort() <= 0 || dto.getPort() > 65535) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "端口不合法");
        }
        if (isBlank(dto.getDatabaseName())) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "库名不能为空");
        }
        if (isBlank(dto.getUsername())) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "用户名不能为空");
        }
        if (requirePassword && isBlank(dto.getPassword())) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "密码不能为空");
        }
    }

    /**
     * 名称唯一性检查（库表上也有唯一索引，这里给出更友好的报错）。
     */
    private void ensureNameUnique(String name, Long excludeId) {
        LambdaQueryWrapper<SqlChatDatasource> q = Wrappers.<SqlChatDatasource>lambdaQuery()
                .eq(SqlChatDatasource::getName, name.trim());
        if (excludeId != null) {
            q.ne(SqlChatDatasource::getId, excludeId);
        }
        if (mapper.selectCount(q) > 0) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "数据源名称已存在: " + name);
        }
    }

    /**
     * 把 DTO 的非空字段写入实体（password 单独处理）。
     */
    private void applyDto(SqlChatDatasource entity, SqlChatDatasourceDTO dto) {
        entity.setName(dto.getName().trim());
        entity.setType(dto.getType().toUpperCase(Locale.ROOT));
        entity.setHost(dto.getHost().trim());
        entity.setPort(dto.getPort());
        entity.setDatabaseName(dto.getDatabaseName().trim());
        entity.setSchemaName(isBlank(dto.getSchemaName()) ? null : dto.getSchemaName().trim());
        entity.setUsername(dto.getUsername().trim());
        entity.setExtraParams(isBlank(dto.getExtraParams()) ? null : dto.getExtraParams().trim());
        entity.setEnabled(dto.getEnabled() == null || dto.getEnabled() ? 1 : 0);
    }

    /**
     * 实体转 VO —— 只输出可公开字段，密码密文绝不返回。
     */
    public SqlChatDatasourceVO toVO(SqlChatDatasource entity) {
        SqlChatDatasourceVO vo = new SqlChatDatasourceVO();
        vo.setId(entity.getId());
        vo.setName(entity.getName());
        vo.setType(entity.getType());
        vo.setHost(entity.getHost());
        vo.setPort(entity.getPort());
        vo.setDatabaseName(entity.getDatabaseName());
        vo.setSchemaName(entity.getSchemaName());
        vo.setUsername(entity.getUsername());
        vo.setExtraParams(entity.getExtraParams());
        vo.setEnabled(entity.getEnabled() != null && entity.getEnabled() == 1);
        vo.setCreatedAt(entity.getCreateTime());
        return vo;
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
