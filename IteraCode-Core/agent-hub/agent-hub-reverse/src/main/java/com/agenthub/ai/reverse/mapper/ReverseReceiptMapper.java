package com.agenthub.ai.reverse.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.agenthub.ai.reverse.entity.ReverseReceipt;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 阶段回执数据访问。
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@Mapper
public interface ReverseReceiptMapper extends BaseMapper<ReverseReceipt> {

    /**
     * 按阶段顺序取某作业的全部回执（前端时间线用）。
     */
    @Select("SELECT * FROM tb_reverse_receipt WHERE job_id = #{jobId} ORDER BY id ASC")
    List<ReverseReceipt> listByJob(@Param("jobId") Long jobId);
}
