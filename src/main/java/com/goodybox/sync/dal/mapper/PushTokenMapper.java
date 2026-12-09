package com.goodybox.sync.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.goodybox.sync.dal.dataobject.PushTokenDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface PushTokenMapper extends BaseMapper<PushTokenDO> {
}
