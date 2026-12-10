package com.agenthub.ai.reverse.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 【新增 2026-12-01】反编译源码目录树节点（GET /jobs/{id}/source/tree，详情页「项目模块」数据源）。
 * 功能：嵌套树结构，仅含目录与 .java 文件两类节点；path 为相对作业 src-decompiled
 * 的路径（统一 / 分隔，可直接传给 GET /jobs/{id}/source 的 path 参数查看源码）；
 * 根节点 name=src-decompiled、path=""（相对自身），children 为第一层条目。
 * 原代码：无此 DTO（此前源码仅能通过类检索行号区间查看，无目录树形态）。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SourceTreeNode {

    /** 节点名（目录名或文件名，不含路径） */
    private String name;

    /** 相对 src-decompiled 的路径（/ 分隔；根节点为 ""） */
    private String path;

    /** 是否目录（false=.java 文件叶子） */
    private boolean dir;

    /** 子节点（目录在前文件在后，各自按名排序；文件节点为空列表） */
    private List<SourceTreeNode> children = new ArrayList<>();
}
