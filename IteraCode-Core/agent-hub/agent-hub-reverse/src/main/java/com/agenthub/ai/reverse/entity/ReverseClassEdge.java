package com.agenthub.ai.reverse.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 类到类的结构依赖边（import / 继承 / 字段类型 / 方法参数类型）。
 * <p>本版不含字节码 invoke 调用边（见文档技术债 T3）。</p>
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@TableName("tb_reverse_class_edge")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReverseClassEdge {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long jobId;

    private String fromFqn;

    private String toFqn;

    /** 引用次数（同一对被引用多次时累加） */
    private Integer weight;
}
