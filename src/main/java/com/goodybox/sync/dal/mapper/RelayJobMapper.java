package com.goodybox.sync.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.goodybox.sync.dal.dataobject.RelayJobDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface RelayJobMapper extends BaseMapper<RelayJobDO> {

    @Select("SELECT COALESCE(MAX(updated_at), 0) FROM relay_jobs WHERE user_id = #{userId}")
    Long maxUpdatedAt(@Param("userId") Long userId);

    @Select("SELECT COUNT(1) FROM relay_jobs WHERE user_id = #{userId} AND status = 'pending' AND expires_at > #{nowMs}")
    int countPending(@Param("userId") Long userId, @Param("nowMs") long nowMs);
}
