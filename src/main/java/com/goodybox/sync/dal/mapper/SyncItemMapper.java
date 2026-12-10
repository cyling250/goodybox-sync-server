package com.goodybox.sync.dal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.goodybox.sync.dal.dataobject.SyncItemDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SyncItemMapper extends BaseMapper<SyncItemDO> {

    /**
     * 锁定读账号 rev 顶行（走 (user_id,rev) 索引，仅锁末行+间隙），取号竞态的串行化点：
     * 并发后到事务在此阻塞至持锁事务提交/回滚。空账号无行可锁返回 null（不起号）。
     * 注意：被阻塞方醒来读到的是语句开始时的旧快照（H2 实测；MySQL 锁定读为当前读，
     * 语义见官方文档），此返回值不可直接用作取号依据。另外必须穿透 MyBatis 会话级
     * 本地缓存（flushCache），否则同事务内第二次调用命中缓存、读不到新快照。
     */
    @Select("SELECT rev FROM sync_items WHERE user_id = #{userId} ORDER BY rev DESC LIMIT 1 FOR UPDATE")
    @org.apache.ibatis.annotations.Options(useCache = false,
            flushCache = org.apache.ibatis.annotations.Options.FlushCachePolicy.TRUE)
    Long lockTopRev(@Param("userId") Long userId);

    /**
     * 账号级下一个 rev：锁定读取号，多设备并发 push 串行化。两段式：
     * 第一发锁顶行排队（行锁 H2/MySQL 语义一致），第二发再锁一次取值——
     * H2 新语句取新快照、MySQL 锁定读为当前读，均见排队后的最新已提交顶行，杜绝旧快照撞号。
     * 不用 MAX+1 聚合：MySQL RR 快照读锁范围不可靠，H2 拒绝聚合+FOR UPDATE。
     * 空账号（全新无行）返回 1；并发首推残余竞态由 uk_items_rev 唯一约束兜底（400 数据冲突）。
     */
    default Long nextRev(Long userId) {
        lockTopRev(userId);
        Long top = lockTopRev(userId);
        return top == null ? 1L : top + 1;
    }

    /** 账号当前最大 rev（游标基线） */
    @Select("SELECT COALESCE(MAX(rev), 0) FROM sync_items WHERE user_id = #{userId}")
    Long maxRev(@Param("userId") Long userId);
}
