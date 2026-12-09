package com.goodybox.sync.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.goodybox.sync.dal.dataobject.SyncItemDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SyncItemMapper extends BaseMapper<SyncItemDO> {

    /** 账号级下一个 rev（MAX+1；单写者事务内无竞态） */
    @Select("SELECT COALESCE(MAX(rev), 0) + 1 FROM sync_items WHERE user_id = #{userId}")
    Long nextRev(@Param("userId") Long userId);

    /** 账号当前最大 rev（游标基线） */
    @Select("SELECT COALESCE(MAX(rev), 0) FROM sync_items WHERE user_id = #{userId}")
    Long maxRev(@Param("userId") Long userId);
}
