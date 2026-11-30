package com.agenthub.ai.reverse.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.agenthub.ai.reverse.entity.ReverseArtifact;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 产物登记数据访问。
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@Mapper
public interface ReverseArtifactMapper extends BaseMapper<ReverseArtifact> {

    /**
     * 按作业取全部产物（按 kind 排序，前端表格用）。
     */
    @Select("SELECT * FROM tb_reverse_artifact WHERE job_id = #{jobId} ORDER BY kind ASC, id ASC")
    List<ReverseArtifact> listByJob(@Param("jobId") Long jobId);
}
