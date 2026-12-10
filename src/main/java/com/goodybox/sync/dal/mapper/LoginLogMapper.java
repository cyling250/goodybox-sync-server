package com.goodybox.sync.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.goodybox.sync.dal.dataobject.LoginLogDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface LoginLogMapper extends BaseMapper<LoginLogDO> {
}
