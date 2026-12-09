package com.goodybox.sync.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.goodybox.sync.dal.dataobject.DeviceDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface DeviceMapper extends BaseMapper<DeviceDO> {
}
