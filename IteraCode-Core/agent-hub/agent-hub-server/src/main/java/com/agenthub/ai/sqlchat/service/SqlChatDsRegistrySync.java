package com.agenthub.ai.sqlchat.service;

import com.agenthub.ai.datasource.entity.DsConfigAdmin;
import com.agenthub.ai.datasource.mapper.DsConfigAdminMapper;
import com.agenthub.ai.dbaccess.model.DbType;
import com.agenthub.ai.dbaccess.model.DsConfig;
import com.agenthub.ai.dbaccess.model.WhitelistRule;
import com.agenthub.ai.dbaccess.store.DsConfigStore;
import com.agenthub.ai.sqlchat.entity.SqlChatDatasource;
import com.agenthub.ai.sqlchat.mapper.SqlChatDatasourceMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;

/**
 * 把 ChatSQL 数据源单向登记到治理层注册表（`t_ds_config` + `t_ds_config_admin`）。
 *
 * <p>为什么需要它：「归因分析智能体」页读的是 {@code sqlchat_datasource}，而「数据源与智能体」页
 * 读的是 {@code t_ds_config}（列表还 INNER JOIN {@code t_ds_config_admin}），两套表之间原本
 * 没有任何同步，导致在 ChatSQL 里配好的数据源在那个页面看不到。本类补这条单向通道
 * （ChatSQL → 治理层），反向不改。</p>
 *
 * <p><b>状态跟随 ChatSQL 的 {@code enabled}</b>：启用 → {@code ACTIVE/status=1}，停用 →
 * {@code DISABLED/status=0}。归因分析智能体页是数据源的唯一录入口与唯一真源，治理层的改动会在
 * 下一次同步时被覆盖。</p>
 *
 * <p>密码引用写成 {@code ${SQLCHAT_DS_{id}_PWD}}，由 {@code SqlChatSecretSource} 在解析时
 * 从智能体库的密文列取明文 —— 注册表仍只持有引用（BR-002），且加库无需配环境变量。</p>
 *
 * <p>同步是 best-effort：任何异常只记日志，绝不影响 ChatSQL 主链路。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@Service
@Order(2)
public class SqlChatDsRegistrySync implements ApplicationRunner {

    /** 治理层 ds_id 前缀，形如 {@code sqlchat-3} */
    static final String DS_ID_PREFIX = "sqlchat-";

    static final String MANAGE_STATE_ACTIVE = "ACTIVE";
    static final String MANAGE_STATE_DISABLED = "DISABLED";
    static final String MANAGE_STATE_DELETED = "DELETED";
    static final String SPACE_BIND_NOT_APPLIED = "NOT_APPLIED";
    static final String HEALTH_UNCHECKED = "UNCHECKED";

    /** 提醒操作员这行是自动生成的，手改会被下次同步覆盖（不含任何凭据） */
    private static final String REMARK = "由归因分析智能体（ChatSQL）自动登记，请勿手工编辑";

    private final DsConfigStore dsConfigStore;
    private final DsConfigAdminMapper adminMapper;
    private final SqlChatDatasourceMapper datasourceMapper;

    public SqlChatDsRegistrySync(DsConfigStore dsConfigStore,
                                 DsConfigAdminMapper adminMapper,
                                 SqlChatDatasourceMapper datasourceMapper) {
        this.dsConfigStore = dsConfigStore;
        this.adminMapper = adminMapper;
        this.datasourceMapper = datasourceMapper;
    }

    /** ChatSQL 数据源 id → 治理层 ds_id */
    static String dsIdOf(Long id) {
        return DS_ID_PREFIX + id;
    }

    /**
     * 幂等登记/更新（best-effort，不抛异常）。
     *
     * <p>每次都按 ChatSQL 当前状态覆写：归因分析智能体页是唯一真源。</p>
     */
    public void sync(SqlChatDatasource ds) {
        if (ds == null || ds.getId() == null) {
            return;
        }
        try {
            String dsId = dsIdOf(ds.getId());
            String manageState = manageStateOf(ds);
            dsConfigStore.save(toConfig(ds, dsId, MANAGE_STATE_ACTIVE.equals(manageState) ? 1 : 0));
            upsertAdmin(dsId, manageState);
        } catch (Exception e) {
            log.warn("ChatSQL 数据源登记到治理层注册表失败（不影响 ChatSQL 使用）: id={}, err={}",
                    ds.getId(), e.getMessage());
        }
    }

    /**
     * ChatSQL 数据源被删除时，把治理层的登记行一起隐藏（best-effort）。
     *
     * <p>用 admin.is_deleted=1 让列表的 INNER JOIN 直接过滤掉，同时把 config.status 归零，
     * 避免 {@code listEnabled()} 仍然返回一个已不存在的连接。</p>
     */
    public void disable(SqlChatDatasource ds) {
        if (ds == null || ds.getId() == null) {
            return;
        }
        try {
            String dsId = dsIdOf(ds.getId());
            dsConfigStore.save(toConfig(ds, dsId, 0));
            adminMapper.update(null, new LambdaUpdateWrapper<DsConfigAdmin>()
                    .eq(DsConfigAdmin::getDsId, dsId)
                    .set(DsConfigAdmin::getManageState, MANAGE_STATE_DELETED)
                    .set(DsConfigAdmin::getIsDeleted, 1)
                    .set(DsConfigAdmin::getUpdateTime, new Date()));
        } catch (Exception e) {
            log.warn("ChatSQL 数据源从治理层注册表移除失败（不影响 ChatSQL 使用）: id={}, err={}",
                    ds.getId(), e.getMessage());
        }
    }

    /**
     * 启动时把治理层登记对齐一遍：只在「缺失 / 被软删 / 状态不符」时才写。
     *
     * <p>状态不符也要修，是因为登记状态语义变更过（早期恒为 DRAFT），存量行需要一次纠正；
     * 对齐后不再重复写，避免每次重启都涨 version。</p>
     */
    @Override
    public void run(ApplicationArguments args) {
        try {
            List<SqlChatDatasource> rows = datasourceMapper.selectList(null);
            int synced = 0;
            for (SqlChatDatasource ds : rows) {
                if (ds.getId() == null) {
                    continue;
                }
                DsConfigAdmin admin = loadAdmin(dsIdOf(ds.getId()));
                boolean stale = admin == null
                        || Integer.valueOf(1).equals(admin.getIsDeleted())
                        || !manageStateOf(ds).equals(admin.getManageState());
                if (!stale) {
                    continue;
                }
                sync(ds);
                synced++;
            }
            if (synced > 0) {
                log.info("ChatSQL 治理层数据源登记已对齐: {} 条", synced);
            }
        } catch (Exception e) {
            log.warn("ChatSQL 治理层数据源登记对齐失败（不影响主应用启动）: {}", e.getMessage());
        }
    }

    private DsConfigAdmin loadAdmin(String dsId) {
        return adminMapper.selectOne(new LambdaQueryWrapper<DsConfigAdmin>().eq(DsConfigAdmin::getDsId, dsId));
    }

    /** 治理层管理状态跟随 ChatSQL 的 enabled（归因分析智能体页为唯一真源） */
    static String manageStateOf(SqlChatDatasource ds) {
        return Integer.valueOf(1).equals(ds.getEnabled()) ? MANAGE_STATE_ACTIVE : MANAGE_STATE_DISABLED;
    }

    /**
     * 管理扩展行 upsert。软删过的行要复活 —— ChatSQL 主键自增在表被清空后可能复用 id，
     * 不复活就会出现「新数据源建好了但治理页看不到」。
     */
    private void upsertAdmin(String dsId, String manageState) {
        DsConfigAdmin existing = loadAdmin(dsId);
        Date now = new Date();
        if (existing == null) {
            adminMapper.insert(newAdmin(dsId, manageState, now));
            return;
        }
        boolean deleted = Integer.valueOf(1).equals(existing.getIsDeleted());
        if (deleted || !manageState.equals(existing.getManageState())) {
            adminMapper.update(null, new LambdaUpdateWrapper<DsConfigAdmin>()
                    .eq(DsConfigAdmin::getDsId, dsId)
                    .set(DsConfigAdmin::getManageState, manageState)
                    .set(DsConfigAdmin::getIsDeleted, 0)
                    .set(DsConfigAdmin::getUpdateTime, now));
        }
    }

    private DsConfigAdmin newAdmin(String dsId, String manageState, Date now) {
        DsConfigAdmin admin = new DsConfigAdmin();
        admin.setDsId(dsId);
        admin.setManageState(manageState);
        admin.setSpaceBindState(SPACE_BIND_NOT_APPLIED);
        admin.setLastHealthState(HEALTH_UNCHECKED);
        admin.setCreatorId(0L);
        admin.setCreateTime(now);
        admin.setUpdateTime(now);
        admin.setIsDeleted(0);
        return admin;
    }

    /**
     * ChatSQL 数据源 → 治理层 {@link DsConfig}。
     *
     * <p>密码只留 {@code ${ENV}} 引用占位（BR-002：明文/密文都不进注册表）；该引用的真源是
     * 智能体库的密文列，由 {@code SqlChatSecretSource} 解析。</p>
     */
    static DsConfig toConfig(SqlChatDatasource ds, String dsId, int status) {
        return DsConfig.builder()
                .dsId(dsId)
                .dsName(ds.getName())
                .dbType(toDbType(ds.getType()))
                .jdbcUrl(SqlChatJdbcService.buildJdbcUrl(ds))
                .readonlyUser(ds.getUsername())
                .readonlyPasswordRef("${SQLCHAT_DS_" + ds.getId() + "_PWD}")
                .spaceName(ds.getDatabaseName())
                .whitelist(WhitelistRule.builder().mode(WhitelistRule.MODE_ALL).build())
                .status(status)
                .remark(REMARK)
                .build();
    }

    /** ChatSQL 的 OCEANBASE 归到治理层的 OCEANBASE_MYSQL（ChatSQL 只装了 MySQL 协议驱动） */
    static DbType toDbType(String type) {
        if (type == null || type.isBlank()) {
            return DbType.MYSQL;
        }
        if ("OCEANBASE".equalsIgnoreCase(type)) {
            return DbType.OCEANBASE_MYSQL;
        }
        DbType parsed = DbType.parse(type);
        return parsed == null ? DbType.MYSQL : parsed;
    }
}
