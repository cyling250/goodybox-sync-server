package com.goodybox.sync.sync;

import com.goodybox.sync.common.ApiException;
import com.goodybox.sync.dal.dataobject.DeviceDO;
import com.goodybox.sync.sync.dto.PullResponse;
import com.goodybox.sync.sync.dto.PushRequest;
import com.goodybox.sync.sync.dto.PushResponse;
import com.goodybox.sync.sync.dto.WaitResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;

/**
 * 同步端点（协议 §4）：pull / push / wait（长轮询，v1.1）。
 */
@RestController
@RequestMapping("/api/v1/sync")
public class SyncController {

    private final SyncService syncService;

    public SyncController(SyncService syncService) {
        this.syncService = syncService;
    }

    @GetMapping("/pull")
    public PullResponse pull(@RequestAttribute("device") DeviceDO device,
                             @RequestParam(value = "cursor", required = false) Long cursor,
                             @RequestParam(value = "limit", required = false) Integer limit) {
        return syncService.pull(device.getUserId(), cursor, limit);
    }

    @PostMapping("/push")
    public PushResponse push(@RequestAttribute("device") DeviceDO device,
                             @RequestBody PushRequest body) {
        return syncService.push(device.getUserId(), body == null ? null : body.items());
    }

    /**
     * 长轮询：挂起至多 25s；同账号 push 落库即唤醒。返回当前账号游标，
     * 客户端对比自身游标决定是否拉取（数据面始终走幂等 pull）。
     */
    @GetMapping("/wait")
    public DeferredResult<WaitResponse> wait(@RequestAttribute("device") DeviceDO device,
                                             @RequestParam(value = "cursor", defaultValue = "0") long cursor) {
        if (cursor < 0) {
            throw ApiException.badRequest("cursor 非法");
        }
        return syncService.wait(device.getUserId(), cursor);
    }
}
