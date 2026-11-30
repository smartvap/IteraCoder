package com.agenthub.ai.sqlchat.controller;

import com.agenthub.ai.base.common.ApplicationConstant;
import com.agenthub.ai.base.common.BaseResponse;
import com.agenthub.ai.base.common.ResultUtils;
import com.agenthub.ai.sqlchat.dto.SqlChatDatasourceDTO;
import com.agenthub.ai.sqlchat.entity.SqlChatDatasource;
import com.agenthub.ai.sqlchat.service.SqlChatDatasourceService;
import com.agenthub.ai.sqlchat.service.SqlChatJdbcService;
import com.agenthub.ai.sqlchat.vo.SqlChatDatasourceVO;
import com.agenthub.ai.sqlchat.vo.SqlChatDatabaseVO;
import com.agenthub.ai.sqlchat.vo.SqlChatSchemaVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * ChatSQL 数据源管理接口。
 *
 * <p>路径与前端 {@code SqlChatApi.Datasources = /sqlchat/datasources} 对齐。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@RestController
@RequestMapping(ApplicationConstant.API_VERSION + "/sqlchat/datasources")
public class SqlChatDatasourceController {

    private final SqlChatDatasourceService datasourceService;
    private final SqlChatJdbcService jdbcService;

    public SqlChatDatasourceController(SqlChatDatasourceService datasourceService,
                                       SqlChatJdbcService jdbcService) {
        this.datasourceService = datasourceService;
        this.jdbcService = jdbcService;
    }

    /** 数据源列表 */
    @GetMapping
    public BaseResponse<List<SqlChatDatasourceVO>> list() {
        return ResultUtils.success(datasourceService.list());
    }

    /** 新增数据源 */
    @PostMapping
    public BaseResponse<SqlChatDatasourceVO> create(@RequestBody SqlChatDatasourceDTO dto) {
        return ResultUtils.success(datasourceService.create(dto));
    }

    /** 修改数据源（密码留空表示不修改） */
    @PutMapping("/{id}")
    public BaseResponse<SqlChatDatasourceVO> update(@PathVariable Long id,
                                                    @RequestBody SqlChatDatasourceDTO dto) {
        return ResultUtils.success(datasourceService.update(id, dto));
    }

    /** 删除数据源 */
    @DeleteMapping("/{id}")
    public BaseResponse<Boolean> delete(@PathVariable Long id) {
        datasourceService.delete(id);
        return ResultUtils.success(true);
    }

    /** 连通性测试，返回 {@code {ok, message, latencyMs}} */
    @PostMapping("/{id}/test")
    public BaseResponse<Map<String, Object>> test(@PathVariable Long id) {
        return ResultUtils.success(datasourceService.test(id));
    }

    /**
     * 数据源下的库列表（含表数与是否有数据）。
     *
     * <p>前端据此决定是否显示「数据库」多选：>1 个库才显示，空库灰显且默认不勾。</p>
     */
    @GetMapping("/{id}/databases")
    public BaseResponse<List<SqlChatDatabaseVO>> databases(@PathVariable Long id) {
        SqlChatDatasource ds = datasourceService.requireById(id);
        return ResultUtils.success(jdbcService.listDatabases(ds));
    }

    /**
     * 读取表结构。
     *
     * @param databases 逗号分隔的库名，可空表示该数据源下的全部库
     * @param tables    逗号分隔的表标识（`库.表` 或裸表名），可空表示全部表
     */
    @GetMapping("/{id}/schema")
    public BaseResponse<SqlChatSchemaVO> schema(@PathVariable Long id,
                                                @RequestParam(required = false) String databases,
                                                @RequestParam(required = false) String tables) {
        SqlChatDatasource ds = datasourceService.requireById(id);
        return ResultUtils.success(
                jdbcService.readSchema(ds, parseList(databases), SqlChatJdbcService.parseTableKeys(tables)));
    }

    /** 逗号分隔 -> 去空去重（保持原大小写，库名交给 JdbcService 归一化） */
    private List<String> parseList(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String s : csv.split(",")) {
            String t = s.trim();
            if (!t.isEmpty() && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }
}
