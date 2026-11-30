package com.agenthub.ai.reverse.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 类索引（业务类），供 Agent 与站内检索使用。
 * <p>不加载全量 graph JSON（189MB），查询一律走本表。</p>
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@TableName("tb_reverse_class")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReverseClassInfo {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long jobId;

    /** 全限定名，形如 com/huawei/crm3ms/order/service/OrderService */
    private String fqn;

    /** 简单类名 */
    private String name;

    /** 包名（点分） */
    private String pkg;

    /** 所属部署包/模块 */
    private String module;

    /** class / interface / enum / annotation */
    private String kind;

    /** 父类简单名，可为空 */
    private String extendsCls;

    /** 源码相对路径（证据定位用） */
    private String filePath;

    private Integer startLine;
    private Integer endLine;

    /** 方法数 */
    private Integer methodCount;

    /** 1=业务类；0=依赖库类 */
    private Integer business;
}
