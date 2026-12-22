package com.goodybox.sync.relay;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.goodybox.sync.common.ApiException;
import com.goodybox.sync.config.AppProperties;
import com.goodybox.sync.dal.dataobject.RelayJobDO;
import com.goodybox.sync.dal.mapper.RelayJobMapper;
import com.goodybox.sync.relay.RelayDtos.JobListResponse;
import com.goodybox.sync.relay.RelayDtos.RelayJobDto;
import com.goodybox.sync.relay.RelayDtos.RelayWaitResponse;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.async.DeferredResult;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 手机远程派活给桌面 GAH 管家的中继服务：
 * - 服务端仅作为盲存中继（支持 E2EE 密文直通），按账号严格隔离；
 * - 桌面端与移动端各自挂 /api/v1/relay/wait 长轮询，指令提交/认领/完结秒级双向唤醒；
 * - claim 采用原子条件更新（status='pending' → 'running'），多台电脑在线也绝不重复执行。
 */
@Service
public class RelayService {

    private static final int MAX_PAYLOAD_CHARS = 65_536;
    private static final int MAX_ERROR_CHARS = 500;
    private static final long DEFAULT_TTL_MS = 24L * 60 * 60 * 1000;
    private static final long KEEP_HISTORY_MS = 7L * 24 * 60 * 60 * 1000;
    private static final int MAX_WAITERS_PER_USER = 16;

    private final RelayJobMapper mapper;
    private final AppProperties properties;
    private final Map<Long, CopyOnWriteArrayList<DeferredResult<RelayWaitResponse>>> waiters =
            new ConcurrentHashMap<>();

    public RelayService(RelayJobMapper mapper, AppProperties properties) {
        this.mapper = mapper;
        this.properties = properties;
    }

    @Transactional
    public RelayJobDto createJob(Long userId, Long sourceDeviceId, String requestedId, String payload, boolean encrypted) {
        if (payload == null || payload.isBlank()) {
            throw ApiException.badRequest("指令内容不能为空");
        }
        if (payload.length() > MAX_PAYLOAD_CHARS) {
            throw ApiException.badRequest("指令内容超长");
        }
        String id = (requestedId != null && !requestedId.isBlank()) ? requestedId.trim() : UUID.randomUUID().toString();
        if (id.length() > 64 || !id.matches("^[A-Za-z0-9_-]+$")) {
            throw ApiException.badRequest("job id 非法");
        }
        long now = System.currentTimeMillis();
        RelayJobDO row = new RelayJobDO();
        row.setId(id);
        row.setUserId(userId);
        row.setSourceDeviceId(sourceDeviceId == null ? 0L : sourceDeviceId);
        row.setWorkerDeviceId(0L);
        row.setStatus("pending");
        row.setEncrypted(encrypted ? 1 : 0);
        row.setCommandPayload(payload);
        row.setResultPayload("");
        row.setErrorMsg("");
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        row.setExpiresAt(now + DEFAULT_TTL_MS);
        mapper.insert(row);
        wakeAfterCommit(userId);
        return toDto(row);
    }

    /**
     * 桌面端锁屏/离桌时向手机端推送重要通知（直接落为 done 态，不触发桌面待认领计数，
     * 仅唤醒手机端 /relay/wait?role=mobile 长轮询；支持与远程派活完全同构的 E2EE 密文盲存）。
     */
    @Transactional
    public RelayJobDto pushDesktopNotice(Long userId, Long sourceDeviceId, String requestedId,
                                         String titlePayload, String bodyPayload, boolean encrypted) {
        if (titlePayload == null || titlePayload.isBlank()) {
            throw ApiException.badRequest("通知标题不能为空");
        }
        String body = bodyPayload == null ? "" : bodyPayload;
        if (titlePayload.length() > MAX_PAYLOAD_CHARS || body.length() > MAX_PAYLOAD_CHARS) {
            throw ApiException.badRequest("通知内容超长");
        }
        String id = (requestedId != null && !requestedId.isBlank())
                ? requestedId.trim()
                : "desk-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        if (id.length() > 64 || !id.matches("^[A-Za-z0-9_-]+$")) {
            throw ApiException.badRequest("notice id 非法");
        }
        long now = System.currentTimeMillis();
        RelayJobDO row = new RelayJobDO();
        row.setId(id);
        row.setUserId(userId);
        row.setSourceDeviceId(sourceDeviceId == null ? 0L : sourceDeviceId);
        row.setWorkerDeviceId(sourceDeviceId == null ? 0L : sourceDeviceId);
        row.setStatus("done");
        row.setEncrypted(encrypted ? 1 : 0);
        row.setCommandPayload(titlePayload);
        row.setResultPayload(body);
        row.setErrorMsg("");
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        row.setExpiresAt(now + DEFAULT_TTL_MS);
        mapper.insert(row);
        wakeAfterCommit(userId);
        return toDto(row);
    }

    public JobListResponse listJobs(Long userId, int limitRaw) {
        int limit = Math.max(1, Math.min(limitRaw, 50));
        List<RelayJobDO> rows = mapper.selectList(Wrappers.<RelayJobDO>lambdaQuery()
                .eq(RelayJobDO::getUserId, userId)
                .orderByDesc(RelayJobDO::getCreatedAt)
                .last("LIMIT " + limit));
        long latest = safeMaxUpdatedAt(userId);
        return new JobListResponse(rows.stream().map(this::toDto).toList(), latest);
    }

    public JobListResponse listPending(Long userId, int limitRaw) {
        int limit = Math.max(1, Math.min(limitRaw, 20));
        long now = System.currentTimeMillis();
        List<RelayJobDO> rows = mapper.selectList(Wrappers.<RelayJobDO>lambdaQuery()
                .eq(RelayJobDO::getUserId, userId)
                .eq(RelayJobDO::getStatus, "pending")
                .gt(RelayJobDO::getExpiresAt, now)
                .orderByAsc(RelayJobDO::getCreatedAt)
                .last("LIMIT " + limit));
        return new JobListResponse(rows.stream().map(this::toDto).toList(), safeMaxUpdatedAt(userId));
    }

    @Transactional
    public RelayJobDto claimJob(Long userId, Long workerDeviceId, String jobId) {
        long now = System.currentTimeMillis();
        int updated = mapper.update(null, Wrappers.<RelayJobDO>lambdaUpdate()
                .set(RelayJobDO::getStatus, "running")
                .set(RelayJobDO::getWorkerDeviceId, workerDeviceId == null ? 0L : workerDeviceId)
                .set(RelayJobDO::getUpdatedAt, now)
                .eq(RelayJobDO::getId, jobId)
                .eq(RelayJobDO::getUserId, userId)
                .eq(RelayJobDO::getStatus, "pending")
                .gt(RelayJobDO::getExpiresAt, now));
        if (updated == 0) {
            throw new ApiException(409, "任务已被认领或不存在");
        }
        RelayJobDO row = mapper.selectById(jobId);
        wakeAfterCommit(userId);
        return toDto(row);
    }

    @Transactional
    public RelayJobDto submitResult(Long userId, Long workerDeviceId, String jobId,
                                    String status, String payload, boolean encrypted, String error) {
        String st = "failed".equals(status) ? "failed" : "done";
        String res = payload == null ? "" : payload;
        if (res.length() > MAX_PAYLOAD_CHARS) {
            res = res.substring(0, MAX_PAYLOAD_CHARS);
        }
        String err = error == null ? "" : error;
        if (err.length() > MAX_ERROR_CHARS) {
            err = err.substring(0, MAX_ERROR_CHARS);
        }
        long now = System.currentTimeMillis();
        int updated = mapper.update(null, Wrappers.<RelayJobDO>lambdaUpdate()
                .set(RelayJobDO::getStatus, st)
                .set(RelayJobDO::getResultPayload, res)
                .set(RelayJobDO::getEncrypted, encrypted ? 1 : 0)
                .set(RelayJobDO::getErrorMsg, err)
                .set(RelayJobDO::getWorkerDeviceId, workerDeviceId == null ? 0L : workerDeviceId)
                .set(RelayJobDO::getUpdatedAt, now)
                .eq(RelayJobDO::getId, jobId)
                .eq(RelayJobDO::getUserId, userId)
                .in(RelayJobDO::getStatus, List.of("pending", "running")));
        if (updated == 0) {
            throw ApiException.notFound("任务不存在或已终结");
        }
        RelayJobDO row = mapper.selectById(jobId);
        wakeAfterCommit(userId);
        return toDto(row);
    }

    public DeferredResult<RelayWaitResponse> waitUpdates(Long userId, long sinceMs, String role) {
        DeferredResult<RelayWaitResponse> res = new DeferredResult<>(properties.getLongPollTimeoutMs());
        long now = System.currentTimeMillis();
        long latest = safeMaxUpdatedAt(userId);
        int pending = mapper.countPending(userId, now);
        boolean desktopReady = "desktop".equals(role) && pending > 0;
        boolean mobileReady = !"desktop".equals(role) && latest > sinceMs;
        if (desktopReady || mobileReady) {
            res.setResult(new RelayWaitResponse(latest, pending));
            return res;
        }
        CopyOnWriteArrayList<DeferredResult<RelayWaitResponse>> list =
                waiters.computeIfAbsent(userId, k -> new CopyOnWriteArrayList<>());
        list.add(res);
        while (list.size() > MAX_WAITERS_PER_USER) {
            DeferredResult<RelayWaitResponse> oldest = list.get(0);
            if (oldest == res) break;
            list.remove(oldest);
            if (!oldest.hasResult()) {
                try { oldest.setResult(new RelayWaitResponse(latest, pending)); } catch (IllegalStateException ignored) {}
            }
        }
        Runnable cleanup = () -> removeWaiter(userId, res);
        res.onCompletion(cleanup);
        res.onError(ex -> cleanup.run());
        res.onTimeout(() -> res.setResult(new RelayWaitResponse(safeMaxUpdatedAt(userId),
                mapper.countPending(userId, System.currentTimeMillis()))));
        // 闭合竞态复查
        long recheckLatest = safeMaxUpdatedAt(userId);
        int recheckPending = mapper.countPending(userId, System.currentTimeMillis());
        if ((("desktop".equals(role) && recheckPending > 0) || (!"desktop".equals(role) && recheckLatest > sinceMs))
                && !res.hasResult()) {
            try { res.setResult(new RelayWaitResponse(recheckLatest, recheckPending)); } catch (IllegalStateException ignored) {}
        }
        return res;
    }

    @Scheduled(fixedDelay = 60 * 60 * 1000L)
    public void sweepOldJobs() {
        long cutoff = System.currentTimeMillis() - KEEP_HISTORY_MS;
        mapper.delete(Wrappers.<RelayJobDO>lambdaQuery().lt(RelayJobDO::getCreatedAt, cutoff));
    }

    private void wakeAfterCommit(Long userId) {
        Runnable wake = () -> wakeWaiters(userId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() { wake.run(); }
            });
        } else {
            wake.run();
        }
    }

    private void wakeWaiters(Long userId) {
        CopyOnWriteArrayList<DeferredResult<RelayWaitResponse>> list = waiters.get(userId);
        if (list == null || list.isEmpty()) return;
        RelayWaitResponse body = new RelayWaitResponse(safeMaxUpdatedAt(userId),
                mapper.countPending(userId, System.currentTimeMillis()));
        for (DeferredResult<RelayWaitResponse> w : list) {
            if (w.hasResult()) continue;
            try {
                w.setResult(body);
                removeWaiter(userId, w);
            } catch (IllegalStateException ignored) {}
        }
    }

    private void removeWaiter(Long userId, DeferredResult<RelayWaitResponse> target) {
        waiters.computeIfPresent(userId, (k, list) -> {
            list.remove(target);
            return list.isEmpty() ? null : list;
        });
    }

    private long safeMaxUpdatedAt(Long userId) {
        Long v = mapper.maxUpdatedAt(userId);
        return v == null ? 0L : v;
    }

    private RelayJobDto toDto(RelayJobDO r) {
        return new RelayJobDto(
                r.getId(), r.getStatus(), r.getEncrypted() != null && r.getEncrypted() != 0,
                r.getCommandPayload(), r.getResultPayload(), r.getErrorMsg(),
                r.getSourceDeviceId() == null ? 0L : r.getSourceDeviceId(),
                r.getWorkerDeviceId() == null ? 0L : r.getWorkerDeviceId(),
                r.getCreatedAt(), r.getUpdatedAt(), r.getExpiresAt());
    }
}
