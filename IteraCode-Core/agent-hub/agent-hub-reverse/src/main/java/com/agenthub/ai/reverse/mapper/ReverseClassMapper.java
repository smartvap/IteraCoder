package com.agenthub.ai.reverse.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.agenthub.ai.reverse.entity.ReverseClassInfo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 类索引数据访问（Agent 检索入口）。
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@Mapper
public interface ReverseClassMapper extends BaseMapper<ReverseClassInfo> {

    /**
     * 按类名/全限定名模糊检索（限制条数，避免大结果集）。
     */
    @Select("SELECT * FROM tb_reverse_class WHERE job_id = #{jobId} "
            + "AND (name LIKE CONCAT('%', #{kw}, '%') OR fqn LIKE CONCAT('%', #{kw}, '%')) "
            + "ORDER BY business DESC, method_count DESC LIMIT #{limit}")
    List<ReverseClassInfo> search(@Param("jobId") Long jobId,
                                  @Param("kw") String kw,
                                  @Param("limit") int limit);
}
