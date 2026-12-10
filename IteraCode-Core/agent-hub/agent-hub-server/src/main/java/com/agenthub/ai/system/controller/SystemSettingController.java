package com.agenthub.ai.system.controller;

import com.agenthub.ai.base.common.ApplicationConstant;
import com.agenthub.ai.base.common.BaseResponse;
import com.agenthub.ai.base.common.ResultUtils;
import com.agenthub.ai.base.context.BaseContext;
import com.agenthub.ai.system.dto.ModelApiSettingDTO;
import com.agenthub.ai.system.dto.ModelApiTestRequest;
import com.agenthub.ai.system.service.ModelApiSettingService;
import com.agenthub.ai.system.vo.ModelApiSettingVO;
import com.agenthub.ai.system.vo.ModelApiTestResultVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 系统设置-模型网络 API（/api/v1/system/model-api**）
 *
 * <p>配置存取（tb_system_setting 单行持久化，重启不丢）+ 连通性测试 + 可用模型列表。
 * apiKey 不写日志、回显脱敏（只回是否已配置 + 末 4 位），见 ModelApiSettingService。</p>
 *
 * @author niezhuangzhuang
 * 更新时间: 2026-12-08
 */
@Tag(name = "SystemSettingController", description = "系统设置-模型网络 API（配置存取/测试连通/模型列表）")
@Slf4j
@RestController
@RequestMapping(ApplicationConstant.API_VERSION + "/system")
public class SystemSettingController {

    private final ModelApiSettingService modelApiSettingService;

    public SystemSettingController(ModelApiSettingService modelApiSettingService) {
        this.modelApiSettingService = modelApiSettingService;
    }

    @Operation(summary = "读取模型网络 API 配置（Key 脱敏）")
    @GetMapping("/model-api")
    public BaseResponse<ModelApiSettingVO> getSetting() {
        return ResultUtils.success(modelApiSettingService.getSetting());
    }

    @Operation(summary = "保存模型网络 API 配置（Key 留空=保留原值）")
    @PutMapping("/model-api")
    public BaseResponse<ModelApiSettingVO> saveSetting(@RequestBody ModelApiSettingDTO dto) {
        return ResultUtils.success(modelApiSettingService.saveSetting(dto, currentUserId()));
    }

    @Operation(summary = "测试连通（OpenAI 兼容 /v1/models，超时 10s）")
    @PostMapping("/model-api/test")
    public BaseResponse<ModelApiTestResultVO> testConnection(@RequestBody(required = false) ModelApiTestRequest req) {
        return ResultUtils.success(modelApiSettingService.testConnection(req));
    }

    /**
     * 【修复 2026-12-08】拉取可用模型列表改为无状态优先
     * 原代码：public BaseResponse&lt;List&lt;String&gt;&gt; models() —— 无参数，固定用 tb_system_setting 已存配置拉取。
     * 问题：前端用当前输入测试连通后，模型列表仍从旧配置拉取（返回库里旧 API 的模型，如本地 Ollama）。
     * 修复：接受显式 baseUrl/apiKey 查询参数（用当前输入实时拉取）；不传时回退已存配置（兼容旧调用）。
     *
     * @author niezhuangzhuang
     * 更新时间: 2026-12-08
     */
    @Operation(summary = "拉取可用模型列表（优先用传入 baseUrl/apiKey，不传回退已存配置）")
    @GetMapping("/model-api/models")
    public BaseResponse<List<String>> models(@RequestParam(required = false) String baseUrl,
                                             @RequestParam(required = false) String apiKey) {
        try {
            return ResultUtils.success(modelApiSettingService.listModels(baseUrl, apiKey));
        } catch (IllegalStateException e) {
            // 未配置 / 拉取失败：返回明确错误信息（code=400）
            return ResultUtils.error(400, e.getMessage());
        }
    }

    /** 当前操作人（base JWT 占位鉴权；无登录态时记 0） */
    private Long currentUserId() {
        Long id = BaseContext.getCurrentId();
        return id == null ? 0L : id;
    }
}
