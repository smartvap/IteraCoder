package com.agenthub.ai.reverse.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 来源目录浏览结果：供前端"浏览选择"对话框逐级进入白名单目录挑选部署包。
 * <p>path 为当前目录绝对路径；parent 为父目录（浏览根列表时为 null）；
 * dirs 为子目录（按名排序）；files 为包文件（.tar.gz/.tgz/.jar/.war/.zip，按名排序，size 字节数）。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SourceBrowseResult {

    /** 当前浏览的目录绝对路径（浏览根列表时为空串） */
    private String path;

    /** 父目录绝对路径；已在白名单根层级时为 null（前端据此隐藏"上一级"） */
    private String parent;

    /** 子目录列表 */
    private List<Entry> dirs;

    /** 包文件列表 */
    private List<Entry> files;

    /**
     * 目录/文件条目：name 显示名，path 绝对路径（点击进入/勾选用），size 文件字节数（目录为 null）。
     *
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Entry {

        private String name;

        private String path;

        /** 文件大小（字节）；目录条目为 null */
        private Long size;
    }
}
