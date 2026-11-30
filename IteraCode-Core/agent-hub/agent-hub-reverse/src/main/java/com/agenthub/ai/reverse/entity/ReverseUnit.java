package com.agenthub.ai.reverse.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 反编译单元（一个 jar 或 classes 目录），按 sha256 去重。
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@TableName("tb_reverse_unit")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReverseUnit {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long jobId;

    /** 单元名（jar 文件名或 classes 目录名） */
    private String unitName;

    /** 去重依据 */
    private String sha256;

    /** 该单元反编译出的 .java 数 */
    private Integer javaFiles;

    /** 反编译耗时（秒） */
    private BigDecimal seconds;

    /** DONE / FAILED */
    private String status;
}
