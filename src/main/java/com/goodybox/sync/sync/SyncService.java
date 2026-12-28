package com.goodybox.sync.sync;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.goodybox.sync.auth.AuthService;
import com.goodybox.sync.auth.LoginLogService;
import com.goodybox.sync.common.ApiException;
import com.goodybox.sync.config.AppProperties;
import com.goodybox.sync.dal.dataobject.SyncItemDO;
import com.goodybox.sync.dal.mapper.SyncItemMapper;
import com.goodybox.sync.sync.dto.PullResponse;
import com.goodybox.sync.sync.dto.PushResponse;
import com.goodybox.sync.sync.dto.SyncItemDto;
import com.goodybox.sync.sync.dto.WaitResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.async.DeferredResult;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 同步域 BO（协议 §3/§4 语义，与 Node 参照实现逐条对齐）：
 *
 *  * items.rev 账号级单调递增（事务内 MAX+1 取号）；
 *  * pull 只返回 cursor 之后的变更（rev 升序、limit 分页），含墓碑，附 rev；
 *  * push 按 uuid upsert：仅当 updated_at 新于现存才应用，逐条回 applied；
 *    updated_at 晚于服务器 5 分钟以上按服务器时间收编（防时钟跑偏压制对端）；
 *  * 墓碑保留 tombstoneKeepDays 天，启动 + 每小时物理清扫（含安全底线：cutoff 不晚
 *    于 now-1 天，见 {@link #sweepTombstones}）；同拍顺带清理登录日志与已吊销设备行；
 *  * 长轮询 /sync/wait：按账号挂 DeferredResult，push 提交后唤醒（返回当前
 *    游标），客户端自行决定是否拉取——数据面始终走幂等 pull。
 */
@Service
public class SyncService {

    private static final Logger log = LoggerFactory.getLogger(SyncService.class);
    private static final long CLOCK_CLAMP_MS = 5 * 60 * 1000L;
    /** 墓碑保留天数安全底线：即使配置/调用方给 0 或负数，cutoff 也不得晚于 now-1 天 */
    private static final int MIN_SAFE_TOMBSTONE_KEEP_DAYS = 1;
    private static final long DAY_MS = 24L * 60L * 60L * 1000L;
    private static final int DEFAULT_LIMIT = 200;
    private static final int MAX_LIMIT = 500;
    private static final int MAX_BATCH_ITEMS = 500;
    private static final Pattern DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern TIME = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");
    private static final DateTimeFormatter STRICT_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private final SyncItemMapper itemMapper;
    private final AppProperties properties;
    private final LoginLogService loginLogService;
    private final AuthService authService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 长轮询挂单：userId → 等待中的 DeferredResult（账号级唤醒） */
    private final Map<Long, CopyOnWriteArrayList<DeferredResult<WaitResponse>>> waiters =
            new ConcurrentHashMap<>();

    public SyncService(SyncItemMapper itemMapper, AppProperties properties, LoginLogService loginLogService,
                       AuthService authService) {
        this.itemMapper = itemMapper;
        this.properties = properties;
        this.loginLogService = loginLogService;
        this.authService = authService;
    }

    // ---- 校验与规范化（协议 §3）----

    /** 客户端条目规范化：非法整条拒绝（400） */
    public SyncItemDto normalize(SyncItemDto raw) {
        if (raw == null) {
            throw ApiException.badRequest("条目缺失");
        }
        SyncItemDto it = new SyncItemDto();
        it.uuid = raw.uuid == null ? "" : raw.uuid;
        if (it.uuid.isEmpty() || it.uuid.length() > 64) {
            throw ApiException.badRequest("uuid 非法");
        }
        if (raw.type != null && !"todo".equals(raw.type)) {
            throw ApiException.badRequest("未知 type");
        }
        it.type = "todo";
        it.date = raw.date == null ? "" : raw.date;
        if (!DATE.matcher(it.date).matches() || !isRealDate(it.date)) {
            throw ApiException.badRequest("date 非法（需 yyyy-MM-dd 且为有效日期）");
        }
        it.text = strField(raw.text, 5000);
        it.title = strField(raw.title, 100);
        it.desc = strField(raw.desc, 10000);
        it.done = raw.done;
        it.time = raw.time == null ? "" : raw.time;
        if (!it.time.isEmpty() && !TIME.matcher(it.time).matches()) {
            throw ApiException.badRequest("time 非法（需 HH:mm 或空）");
        }
        if (raw.remindMinutes < -1 || raw.remindMinutes > 720) {
            throw ApiException.badRequest("remindMinutes 非法（-1/0/1..720）");
        }
        it.remindMinutes = raw.remindMinutes;
        if (raw.updated_at == null || raw.updated_at < 0) {
            throw ApiException.badRequest("updated_at 非法");
        }
        it.updated_at = raw.updated_at;
        it.deleted = raw.deleted;
        return it;
    }

    private static boolean isRealDate(String s) {
        try {
            LocalDate.parse(s, STRICT_DATE);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String strField(String v, int max) {
        String s = v == null ? "" : v;
        if (s.length() > max) {
            throw ApiException.badRequest("字段超长");
        }
        return s;
    }

    /** 时钟收编（协议 §4.2）：晚于服务器 5 分钟以上按服务器时间收编 */
    public static long clampUpdatedAt(long updatedAt, long nowMs) {
        return updatedAt > nowMs + CLOCK_CLAMP_MS ? nowMs : updatedAt;
    }

    // ---- pull ----

    public PullResponse pull(Long userId, Long cursorRaw, Integer limitRaw) {
        long cursor = cursorRaw == null ? 0 : cursorRaw;
        if (cursor < 0) {
            throw ApiException.badRequest("cursor 非法");
        }
        int limit = limitRaw == null ? DEFAULT_LIMIT : limitRaw;
        if (limit < 1 || limit > MAX_LIMIT) {
            throw ApiException.badRequest("limit 非法（1..500）");
        }
        List<SyncItemDO> rows = itemMapper.selectList(Wrappers.<SyncItemDO>lambdaQuery()
                .eq(SyncItemDO::getUserId, userId)
                .gt(SyncItemDO::getRev, cursor)
                .orderByAsc(SyncItemDO::getRev)
                .last("LIMIT " + limit));
        List<SyncItemDto> changes = new ArrayList<>(rows.size());
        for (SyncItemDO r : rows) {
            changes.add(toDto(r));
        }
        long newCursor = rows.isEmpty() ? cursor : rows.get(rows.size() - 1).getRev();
        return new PullResponse(changes, newCursor, System.currentTimeMillis());
    }

    private SyncItemDto toDto(SyncItemDO r) {
        SyncItemDto d = new SyncItemDto();
        d.uuid = r.getUuid();
        d.type = r.getType();
        d.date = r.getDate();
        d.deleted = r.getDeleted() != 0;
        d.updated_at = r.getUpdatedAt();
        d.rev = r.getRev();
        try {
            Map<String, Object> payload = objectMapper.readValue(r.getData(),
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                    });
            d.text = String.valueOf(payload.getOrDefault("text", ""));
            d.title = String.valueOf(payload.getOrDefault("title", ""));
            d.desc = String.valueOf(payload.getOrDefault("desc", ""));
            d.done = Boolean.TRUE.equals(payload.get("done"));
            d.time = String.valueOf(payload.getOrDefault("time", ""));
            Object remind = payload.get("remindMinutes");
            d.remindMinutes = remind instanceof Number n ? n.intValue() : -1;
        } catch (Exception e) {
            log.warn("item data JSON 解析失败 uuid={}（按空字段下发）", r.getUuid());
        }
        return d;
    }

    // ---- push ----

    @Transactional
    public PushResponse push(Long userId, List<SyncItemDto> rawItems) {
        if (rawItems == null) {
            throw ApiException.badRequest("缺少 items 数组");
        }
        if (rawItems.size() > MAX_BATCH_ITEMS) {
            throw ApiException.badRequest("单批条目超限（500）");
        }
        long nowMs = System.currentTimeMillis();
        List<Boolean> applied = new ArrayList<>(rawItems.size());
        for (SyncItemDto raw : rawItems) {
            SyncItemDto item = normalize(raw);
            item.updated_at = clampUpdatedAt(item.updated_at, nowMs);
            applied.add(applyOne(userId, item));
        }
        Long cursor = itemMapper.maxRev(userId);
        long wakeCursor = cursor == null ? 0 : cursor;
        // 提交后唤醒：事务内唤醒早于 commit，对端被唤醒即拉可能读到旧数据（假空轮）；
        // afterCommit 保证唤醒即拉必有数据
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    wakeWaiters(userId, wakeCursor);
                }
            });
        } else {
            // 防御分支：无事务同步激活时直接同步唤醒（语义退回旧路径，不影响正确性）
            wakeWaiters(userId, wakeCursor);
        }
        return new PushResponse(applied, wakeCursor, System.currentTimeMillis());
    }

    /**
     * 单条 upsert（LWW）：仅当 updated_at 新于现存才应用（事务内占号进 rev 序列）。
     * 并发首推同 uuid：两事务可能都判 existing==null 而双 insert 撞 PK (user_id,uuid)——
     * 捕获 DuplicateKeyException 后按 (user_id,uuid) 重读该行（FOR UPDATE 当前读，穿透
     * RR 快照），转入与既有路径相同的 LWW 比较与更新，异常不冒泡、批内其余条目不受牵连。
     */
    private boolean applyOne(Long userId, SyncItemDto item) {
        SyncItemDO existing = itemMapper.selectOne(Wrappers.<SyncItemDO>lambdaQuery()
                .eq(SyncItemDO::getUserId, userId)
                .eq(SyncItemDO::getUuid, item.uuid));
        if (existing != null && item.updated_at <= existing.getUpdatedAt()) {
            return false;
        }
        String data;
        try {
            data = objectMapper.writeValueAsString(Map.of(
                    "text", item.text,
                    "title", item.title,
                    "desc", item.desc,
                    "done", item.done,
                    "time", item.time,
                    "remindMinutes", item.remindMinutes));
        } catch (Exception e) {
            throw new IllegalStateException("item data 序列化失败", e);
        }
        SyncItemDO row = new SyncItemDO();
        row.setUserId(userId);
        row.setUuid(item.uuid);
        row.setType(item.type);
        row.setDate(item.date);
        row.setData(data);
        row.setDeleted(item.deleted ? 1 : 0);
        row.setUpdatedAt(item.updated_at);
        row.setRev(itemMapper.nextRev(userId));
        if (existing == null) {
            try {
                itemMapper.insert(row);
                return true;
            } catch (DuplicateKeyException e) {
                existing = itemMapper.selectOne(Wrappers.<SyncItemDO>lambdaQuery()
                        .eq(SyncItemDO::getUserId, userId)
                        .eq(SyncItemDO::getUuid, item.uuid)
                        .last("FOR UPDATE"));
                if (existing == null) {
                    // 理论不可达：撞的是 (user_id,uuid) 之外的唯一键（如空账号并发取号残余撞
                    // uk_items_rev 且本 uuid 尚无行）——维持旧行为向上抛，由全局兜底回协议 400
                    throw e;
                }
                if (item.updated_at <= existing.getUpdatedAt()) {
                    // 对端已落库且不旧于本端：本条按 LWW 丢弃（占用的 rev 留空档，不影响游标语义）
                    return false;
                }
                updateRow(userId, row);
                return true;
            }
        } else {
            updateRow(userId, row);
        }
        return true;
    }

    /** 按 (user_id,uuid) 原位更新条目内容与 LWW 时间戳 */
    private void updateRow(Long userId, SyncItemDO row) {
        itemMapper.update(row, Wrappers.<SyncItemDO>lambdaUpdate()
                .eq(SyncItemDO::getUserId, userId)
                .eq(SyncItemDO::getUuid, row.getUuid()));
    }

    // ---- 墓碑清扫 ----

    /**
     * 物理清除超过保留期的墓碑（幂等；启动 + 每小时执行）。
     *
     * <p><b>硬底线</b>：cutoff 不得晚于 now-1 天（keepDays 至少按 1 天算）。配置层已有
     * {@code @Min(1)}，这里再兜一层，防"校验被绕过"的路径（测试直调 new AppProperties、
     * 后续换配置源、或经内部调用传参）——keepDays=0 会让 cutoff=now、负数会让 cutoff
     * 落在未来，一次清扫即清空全部墓碑，对端尚未拉取的删除永久丢失且不可回滚。
     * 触发底线时打 warn 留痕（配置异常要能在巡检日志里看见）。
     */
    public int sweepTombstones(Long userId, long nowMs, int keepDays) {
        int effectiveKeepDays = Math.max(keepDays, MIN_SAFE_TOMBSTONE_KEEP_DAYS);
        if (effectiveKeepDays != keepDays) {
            log.warn("tombstone_sweep_floor 触发：keepDays={} 低于安全底线，按 {} 天保留"
                            + "（配置 @Min(1) 应已拦截，此为兜底；否则一次清扫会清空全部墓碑）userId={}",
                    keepDays, MIN_SAFE_TOMBSTONE_KEEP_DAYS, userId);
        }
        long cutoff = nowMs - effectiveKeepDays * DAY_MS;
        return itemMapper.delete(Wrappers.<SyncItemDO>lambdaQuery()
                .eq(SyncItemDO::getUserId, userId)
                .eq(SyncItemDO::getDeleted, 1)
                .lt(SyncItemDO::getUpdatedAt, cutoff));
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        sweepAll();
        loginLogService.sweepLoginLogs(); // 登录日志 90 天清扫与墓碑同拍（旁路，失败仅告警）
        authService.sweepRevokedDevices(); // 已吊销设备行 90 天清扫同拍（旁路，失败仅告警）
    }

    @Scheduled(fixedDelay = 60 * 60 * 1000L)
    public void scheduledSweep() {
        sweepAll();
        loginLogService.sweepLoginLogs(); // 登录日志 90 天清扫与墓碑同拍（旁路，失败仅告警）
        authService.sweepRevokedDevices(); // 已吊销设备行 90 天清扫同拍（旁路，失败仅告警）
    }

    private void sweepAll() {
        // 一期单用户：全表按 user 分组清一次（多账号扩展时改游标分页遍历）
        List<Long> userIds = itemMapper.selectList(Wrappers.<SyncItemDO>lambdaQuery()
                        .select(SyncItemDO::getUserId)
                        .groupBy(SyncItemDO::getUserId))
                .stream().map(SyncItemDO::getUserId).toList();
        for (Long uid : userIds) {
            int removed = sweepTombstones(uid, System.currentTimeMillis(),
                    properties.getTombstoneKeepDays());
            if (removed > 0) {
                log.info("tombstone_swept userId={} removed={}", uid, removed);
            }
        }
    }

    // ---- 长轮询（协议 v1.3 §4.4）----

    /**
     * 挂起等待账号级变更：超过 timeout 前有 push 落库 → 立即返回当前游标；
     * 超时 → 返回当前游标（客户端对比自身游标决定是否拉取）。数据面始终走 pull。
     */
    public DeferredResult<WaitResponse> wait(Long userId, long clientCursor) {
        DeferredResult<WaitResponse> result = new DeferredResult<>(
                properties.getLongPollTimeoutMs());
        Long current = itemMapper.maxRev(userId);
        long baseline = current == null ? 0 : current;
        // 挂单前已领先 → 立即返回（无变更时也告知基线，客户端自行判断）
        if (baseline > clientCursor) {
            result.setResult(new WaitResponse(baseline));
            return result;
        }
        CopyOnWriteArrayList<DeferredResult<WaitResponse>> list =
                waiters.computeIfAbsent(userId, k -> new CopyOnWriteArrayList<>());
        list.add(result);
        Runnable cleanup = () -> list.remove(result);
        result.onCompletion(cleanup);
        result.onTimeout(() -> result.setResult(new WaitResponse(baseline)));
        // 挂单窗口闭合复查：读 baseline 与挂单之间若 push 提交并唤醒，本 waiter
        // 错过 wakeWaiters 的遍历快照，只能干等超时（正确性无损、体验劣化一个周期）——
        // 挂单后重读一次 maxRev，已领先游标则当场自答（摘单由 onCompletion 回调完成）
        Long recheck = itemMapper.maxRev(userId);
        if (recheck != null && recheck > clientCursor && !result.hasResult()) {
            try {
                result.setResult(new WaitResponse(recheck));
            } catch (IllegalStateException e) {
                // 超时/完成回调抢先定型则跳过（摘单已由回调负责）
            }
        }
        return result;
    }

    /**
     * push 事务提交后按账号唤醒挂单：逐个唤醒成功才从列表摘除（不整体清空）——
     * 遍历开始后新挂入的 waiter 留在列表，等下次 push 或超时兜底，不会丢；
     * 已定型（超时/完成回调先到）的 waiter 跳过，唤醒循环永不向调用线程抛异常。
     */
    private void wakeWaiters(Long userId, long cursor) {
        CopyOnWriteArrayList<DeferredResult<WaitResponse>> list = waiters.get(userId);
        if (list == null || list.isEmpty()) {
            return;
        }
        WaitResponse body = new WaitResponse(cursor);
        for (DeferredResult<WaitResponse> w : list) {
            if (w.hasResult()) {
                continue;
            }
            try {
                w.setResult(body);
                list.remove(w); // 唤醒成功才摘除；晚于遍历快照挂入的不受影响
            } catch (IllegalStateException e) {
                // 超时/完成回调竞态，已定型则跳过（摘单由 onCompletion 回调负责）
            }
        }
    }
}
