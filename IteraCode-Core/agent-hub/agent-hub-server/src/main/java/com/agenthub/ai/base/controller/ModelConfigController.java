package com.agenthub.ai.base.controller;

import com.agenthub.ai.base.context.BaseContext;
import com.agenthub.ai.base.entity.ModelConfigEntity;
import com.agenthub.ai.base.mapper.ModelConfigMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Date;
import java.util.List;

/**
 * 模型配置 CRUD（/api/v1/model/config，tb_model_config）
 *
 * <p>【修复 2026-12-08】列表/新增接口注入参数由 reactive ServerHttpRequest 改为 jakarta HttpServletRequest。
 * 原代码：import org.springframework.http.server.reactive.ServerHttpRequest；
 *         public List&lt;ModelConfigEntity&gt; list(..., ServerHttpRequest request) /
 *         public ModelConfigEntity add(@RequestBody ModelConfigEntity entity, ServerHttpRequest request)。
 * 问题：本项目同时引入 spring-boot-starter-web 与 starter-webflux，MVC（servlet）优先生效，
 *       WebFlux 的 ServerHttpRequest 无法作为控制器参数解析，GET/POST /model/config 返回 500
 *       「No primary or single unique constructor found for interface ...ServerHttpRequest」，
 *       导致模型配置管理列表恒为空、新增配置实际未落库（前端误以为保存成功后消失）。
 * 修复：按 TokenUsageController/ChatController2 既有惯例改用 jakarta.servlet.http.HttpServletRequest，
 *       getClientIp 同步改为 getHeader(X-Forwarded-For)/getRemoteAddr。
 *
 * @author niezhuangzhuang
 * 更新时间: 2026-12-08
 */
@RestController
@RequestMapping("/api/v1/model/config")
@RequiredArgsConstructor
public class ModelConfigController {

    private final ModelConfigMapper mapper;

    @GetMapping
    public List<ModelConfigEntity> list(HttpServletRequest request,
            @RequestParam(required = false) Long userId) {
        String ip = getClientIp(request);
        LambdaQueryWrapper<ModelConfigEntity> qw = new LambdaQueryWrapper<>();
        qw.eq(ModelConfigEntity::getIsActive, 1);
        if (userId != null) {
            qw.eq(ModelConfigEntity::getUserId, userId);
        } else {
            // 【修复 2026-12-08】列表可见性：保存与查询的用户维度对齐
            // 原代码：仅查 user_id IS NULL AND ip_address = ip（匿名游客数据）。
            // 问题：免登录模式（jwt.enabled=false）下新增接口固定写入 user_id=1522022（fixed-user-id），
            //       而前端跳登录时 localStorage 无 userId、列表请求不带 userId 参数 → 走原分支恒查不到，
            //       表现为「保存后列表为空」。
            // 修复：不传 userId 时改为 OR 联合两类数据——当前上下文用户写入的 + 匿名游客（NULL user_id+ip）写入的，
            //       保持旧匿名数据可见性不变。
            // @author niezhuangzhuang
            Long currentId = BaseContext.getCurrentId();
            qw.and(w -> w.eq(currentId != null, ModelConfigEntity::getUserId, currentId)
                    .or()
                    .isNull(ModelConfigEntity::getUserId)
                    .eq(ModelConfigEntity::getIpAddress, ip));
        }
        qw.orderByAsc(ModelConfigEntity::getId);
        return mapper.selectList(qw);
    }

    @PostMapping
    public ModelConfigEntity add(@RequestBody ModelConfigEntity entity, HttpServletRequest request) {
        String ip = getClientIp(request);
        if (entity.getUserId() == null) entity.setUserId(BaseContext.getCurrentId());
        entity.setIpAddress(ip);
        entity.setCreateTime(new Date());
        entity.setUpdateTime(new Date());
        if (entity.getIsActive() == null) entity.setIsActive(1);
        mapper.insert(entity);
        return entity;
    }

    @PutMapping("/{id}")
    public ModelConfigEntity update(@PathVariable Long id, @RequestBody ModelConfigEntity entity) {
        entity.setId(id);
        entity.setUpdateTime(new Date());
        mapper.updateById(entity);
        return entity;
    }

    @DeleteMapping("/{id}")
    public String delete(@PathVariable Long id) {
        mapper.deleteById(id);
        return "ok";
    }

    /** 【修复 2026-12-08】随参数类型改 servlet API（与 ChatController2.getClientIp 惯例一致） */
    private String getClientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Forwarded-For");
        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getHeader("X-Real-IP");
        }
        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getRemoteAddr() != null ? request.getRemoteAddr() : "127.0.0.1";
        }
        if (ip != null && ip.contains(",")) ip = ip.split(",")[0].trim();
        return ip != null ? ip : "127.0.0.1";
    }
}
