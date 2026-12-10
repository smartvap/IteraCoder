package com.agenthub.ai.system.service;

import com.agenthub.ai.system.dto.ModelApiSettingDTO;
import com.agenthub.ai.system.dto.ModelApiTestRequest;
import com.agenthub.ai.system.entity.SystemSettingEntity;
import com.agenthub.ai.system.mapper.SystemSettingMapper;
import com.agenthub.ai.system.vo.ModelApiSettingVO;
import com.agenthub.ai.system.vo.ModelApiTestResultVO;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 系统设置-模型网络 API 配置服务
 *
 * <p>职责：配置存取（tb_system_setting 单行）、连通性测试（OpenAI 兼容 {baseUrl}/v1/models）、
 * 可用模型列表拉取。HTTP 用 JDK 11+ HttpClient，不引新依赖。</p>
 *
 * <p>apiKey 安全约定：任何日志（含异常栈打印）不输出 Key；查询回显只给
 * 「是否已配置 + 末 4 位」；保存时 Key 留空表示保留原值，前端重输才覆盖。</p>
 *
 * @author niezhuangzhuang
 * 更新时间: 2026-12-08
 */
@Slf4j
@Service
public class ModelApiSettingService {

    /** 单行配置固定主键 */
    private static final long ROW_ID = 1L;

    /** 连通性测试超时（连接 + 请求均为 10s） */
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final SystemSettingMapper settingMapper;
    private final ObjectMapper objectMapper;

    /** JDK HttpClient：连接超时 10s（请求级超时在每个 HttpRequest 上另设） */
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .build();

    public ModelApiSettingService(SystemSettingMapper settingMapper, ObjectMapper objectMapper) {
        this.settingMapper = settingMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 读取配置（apiKey 脱敏：只回是否已配置 + 末 4 位）
     */
    public ModelApiSettingVO getSetting() {
        return toVo(loadRow());
    }

    /**
     * 保存配置（upsert 单行；apiKey 留空 = 保留已存 Key，重输 = 覆盖）
     */
    public ModelApiSettingVO saveSetting(ModelApiSettingDTO dto, Long userId) {
        SystemSettingEntity row = loadRow();
        boolean isNew = row == null;
        if (isNew) {
            row = new SystemSettingEntity();
            row.setId(ROW_ID);
        }

        // 原代码：无此功能（新增）。保存语义：baseUrl/enabled/remark 直接覆盖；Key 留空保留原值。
        row.setBaseUrl(trimToNull(dto.getBaseUrl()));
        row.setEnabled(dto.getEnabled() == null ? 1 : dto.getEnabled());
        row.setRemark(trimToNull(dto.getRemark()));
        row.setUpdatedBy(userId == null ? 0L : userId);
        String incomingKey = trimToNull(dto.getApiKey());
        if (incomingKey != null) {
            // 仅在用户重输 Key 时覆盖；日志不打印 Key
            row.setApiKey(incomingKey);
        }
        if (isNew) {
            settingMapper.insert(row);
        } else {
            settingMapper.updateById(row);
        }
        log.info("模型 API 配置已保存，id={}, baseUrl={}, keyUpdated={}", ROW_ID, row.getBaseUrl(), incomingKey != null);
        return toVo(row);
    }

    /**
     * 测试连通：用传入（优先）或已存的 baseUrl+key 调 OpenAI 兼容 {baseUrl}/v1/models
     *
     * <p>超时 10s；失败分类：TIMEOUT / AUTH_FAILED(401/403) / NETWORK_ERROR / HTTP_ERROR / PARSE_ERROR。
     * 测试不落库，便于保存前先验证。</p>
     */
    public ModelApiTestResultVO testConnection(ModelApiTestRequest req) {
        SystemSettingEntity stored = loadRow();
        String baseUrl = firstNonBlank(req == null ? null : req.getBaseUrl(),
                stored == null ? null : stored.getBaseUrl());
        String apiKey = firstNonBlank(req == null ? null : req.getApiKey(),
                stored == null ? null : stored.getApiKey());
        if (baseUrl == null) {
            ModelApiTestResultVO vo = new ModelApiTestResultVO();
            vo.setSuccess(false);
            vo.setMessage("请先填写请求地址");
            vo.setErrorType("NETWORK_ERROR");
            return vo;
        }

        String url = buildModelsUrl(baseUrl);
        long start = System.currentTimeMillis();
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(TIMEOUT)
                    .header("Accept", "application/json")
                    .GET();
            if (apiKey != null) {
                // OpenAI 兼容鉴权：Authorization: Bearer {key}（Header 不写日志）
                builder.header("Authorization", "Bearer " + apiKey);
            }
            HttpResponse<String> resp = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            long latency = System.currentTimeMillis() - start;
            int status = resp.statusCode();
            // 日志只记 URL 与状态码，不记请求头（含 Key）
            log.info("模型 API 连通性测试：url={}, status={}, latencyMs={}", url, status, latency);
            if (status == 401 || status == 403) {
                return fail(latency, "AUTH_FAILED", "API Key 无效或无权限（HTTP " + status + "）");
            }
            if (status != 200) {
                return fail(latency, "HTTP_ERROR", "服务返回 HTTP " + status);
            }
            JsonNode data = objectMapper.readTree(resp.body()).path("data");
            int count = data.isArray() ? data.size() : 0;
            ModelApiTestResultVO vo = new ModelApiTestResultVO();
            vo.setSuccess(true);
            vo.setLatencyMs(latency);
            vo.setModelCount(count);
            vo.setMessage("连接成功，发现 " + count + " 个模型");
            return vo;
        } catch (HttpTimeoutException e) {
            log.warn("模型 API 连通性测试超时：url={}", url);
            return fail(null, "TIMEOUT", "请求超时（10 秒无响应）");
        } catch (ConnectException e) {
            log.warn("模型 API 连接失败：url={}", url);
            return fail(null, "NETWORK_ERROR", "网络不通：无法连接 " + url);
        } catch (Exception e) {
            // 兼容地址格式错误（URI 解析失败）、响应非 JSON 等；异常消息可能含 URL 但不含 Key
            log.warn("模型 API 连通性测试异常：url={}, type={}", url, e.getClass().getSimpleName());
            return fail(null, "NETWORK_ERROR", "网络异常：" + e.getClass().getSimpleName());
        }
    }

    /**
     * 【修复 2026-12-08】拉取可用模型列表改为无状态优先
     * 原代码：public List<String> listModels() —— 无参数，固定读 tb_system_setting 单行已存配置。
     * 问题：用户在表单填新地址/Key 测试连通成功后，拉模型列表仍用库里旧配置，
     *       下拉显示的是旧 API 的模型（如本地 Ollama 的 qwen 模型），并非当前输入的 API。
     * 修复：显式传入 baseUrl/apiKey 优先（用当前输入实时拉取，不落库、不读旧值）；
     *       不传时回退 tb_system_setting 已存配置（兼容旧调用）。
     *
     * @param baseUrl 模型 API 请求地址（可选，空则回退已存配置）
     * @param apiKey  API Key（可选，空则回退已存配置；不写日志）
     * @throws IllegalStateException 地址缺失或拉取失败时
     * @author niezhuangzhuang
     * 更新时间: 2026-12-08
     */
    public List<String> listModels(String baseUrl, String apiKey) {
        SystemSettingEntity stored = loadRow();
        String effectiveBaseUrl = firstNonBlank(baseUrl, stored == null ? null : stored.getBaseUrl());
        String effectiveApiKey = firstNonBlank(apiKey, stored == null ? null : stored.getApiKey());
        if (effectiveBaseUrl == null) {
            throw new IllegalStateException("请先填写请求地址（或先保存配置）");
        }
        String url = buildModelsUrl(effectiveBaseUrl);
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(TIMEOUT)
                    .header("Accept", "application/json")
                    .GET();
            if (effectiveApiKey != null) {
                builder.header("Authorization", "Bearer " + effectiveApiKey);
            }
            HttpResponse<String> resp = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                throw new IllegalStateException("拉取模型列表失败：HTTP " + resp.statusCode());
            }
            JsonNode data = objectMapper.readTree(resp.body()).path("data");
            List<String> ids = new ArrayList<>();
            if (data.isArray()) {
                data.forEach(n -> {
                    String id = n.path("id").asText(null);
                    if (id != null) {
                        ids.add(id);
                    }
                });
            }
            return ids;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            // 不打印异常详情（可能含环境信息），只记类型
            log.warn("拉取模型列表异常：url={}, type={}", url, e.getClass().getSimpleName());
            throw new IllegalStateException("拉取模型列表失败：" + e.getClass().getSimpleName());
        }
    }

    // ===== 内部工具 =====

    /** 读单行配置（无则 null） */
    private SystemSettingEntity loadRow() {
        return settingMapper.selectById(ROW_ID);
    }

    /** 实体 → 脱敏 VO（不回传完整 Key） */
    private ModelApiSettingVO toVo(SystemSettingEntity row) {
        ModelApiSettingVO vo = new ModelApiSettingVO();
        if (row == null) {
            vo.setApiKeyConfigured(false);
            vo.setEnabled(1);
            return vo;
        }
        vo.setBaseUrl(row.getBaseUrl());
        boolean configured = row.getApiKey() != null && !row.getApiKey().isEmpty();
        vo.setApiKeyConfigured(configured);
        // 脱敏：只回末 4 位
        vo.setApiKeyTail(configured ? row.getApiKey().substring(row.getApiKey().length() - 4) : null);
        vo.setEnabled(row.getEnabled());
        vo.setRemark(row.getRemark());
        vo.setUpdateTime(row.getUpdateTime());
        return vo;
    }

    /**
     * 拼模型列表 URL：兼容两种填法——
     * 以 /v1 结尾（如 http://localhost:11434/v1）直接拼 /models；
     * 不带 /v1（如 https://api.deepseek.com）拼 /v1/models。
     */
    private String buildModelsUrl(String baseUrl) {
        String url = baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url.endsWith("/v1") ? url + "/models" : url + "/v1/models";
    }

    private ModelApiTestResultVO fail(Long latencyMs, String errorType, String message) {
        ModelApiTestResultVO vo = new ModelApiTestResultVO();
        vo.setSuccess(false);
        vo.setLatencyMs(latencyMs);
        vo.setModelCount(0);
        vo.setMessage(message);
        vo.setErrorType(errorType);
        return vo;
    }

    private String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a.trim();
        }
        if (b != null && !b.isBlank()) {
            return b.trim();
        }
        return null;
    }

    private String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
