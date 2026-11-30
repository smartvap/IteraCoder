package com.agenthub.ai.reverse.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.agenthub.ai.reverse.entity.ReverseClassEdge;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 类依赖边数据访问。
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@Mapper
public interface ReverseClassEdgeMapper extends BaseMapper<ReverseClassEdge> {

    /**
     * 某类依赖了谁（出边 Top-N）。
     */
    @Select("SELECT to_fqn AS fqn, SUM(weight) AS w FROM tb_reverse_class_edge "
            + "WHERE job_id = #{jobId} AND from_fqn = #{fqn} "
            + "GROUP BY to_fqn ORDER BY w DESC LIMIT #{topN}")
    List<Map<String, Object>> topOut(@Param("jobId") Long jobId,
                                     @Param("fqn") String fqn,
                                     @Param("topN") int topN);

    /**
     * 谁依赖了某类（入边 Top-N）。
     */
    @Select("SELECT from_fqn AS fqn, SUM(weight) AS w FROM tb_reverse_class_edge "
            + "WHERE job_id = #{jobId} AND to_fqn = #{fqn} "
            + "GROUP BY from_fqn ORDER BY w DESC LIMIT #{topN}")
    List<Map<String, Object>> topIn(@Param("jobId") Long jobId,
                                    @Param("fqn") String fqn,
                                    @Param("topN") int topN);

    /**
     * 被依赖最多的类（按入边权重汇总）。
     * <p>module 为空时统计全作业。</p>
     */
    @Select({"<script>",
            "SELECT e.to_fqn AS fqn, c.name AS name, c.pkg AS pkg, SUM(e.weight) AS w ",
            "FROM tb_reverse_class_edge e JOIN tb_reverse_class c ",
            "  ON c.job_id = e.job_id AND c.fqn = e.to_fqn ",
            "WHERE e.job_id = #{jobId} ",
            "<if test='module != null and module != \"\"'> AND c.module = #{module} </if>",
            "GROUP BY e.to_fqn, c.name, c.pkg ORDER BY w DESC LIMIT #{topN}",
            "</script>"})
    List<Map<String, Object>> topReferenced(@Param("jobId") Long jobId,
                                            @Param("module") String module,
                                            @Param("topN") int topN);
}
