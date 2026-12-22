package com.goodybox.sync.relay;

import com.goodybox.sync.dal.dataobject.DeviceDO;
import com.goodybox.sync.relay.RelayDtos.CreateJobRequest;
import com.goodybox.sync.relay.RelayDtos.JobListResponse;
import com.goodybox.sync.relay.RelayDtos.PushNoticeRequest;
import com.goodybox.sync.relay.RelayDtos.RelayJobDto;
import com.goodybox.sync.relay.RelayDtos.RelayWaitResponse;
import com.goodybox.sync.relay.RelayDtos.ResultRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;

/**
 * 手机远程派活给桌面 GAH 管家的中继端点（受 /api/v1/** Bearer AuthInterceptor 保护）。
 */
@RestController
@RequestMapping("/api/v1/relay")
public class RelayController {

    private final RelayService relayService;

    public RelayController(RelayService relayService) {
        this.relayService = relayService;
    }

    @PostMapping("/jobs")
    public RelayJobDto createJob(@RequestAttribute("device") DeviceDO device,
                                 @RequestBody CreateJobRequest body) {
        return relayService.createJob(
                device.getUserId(), device.getId(),
                body == null ? null : body.id(),
                body == null ? null : body.payload(),
                body != null && body.encrypted());
    }

    @PostMapping("/notice")
    public RelayJobDto pushNotice(@RequestAttribute("device") DeviceDO device,
                                  @RequestBody PushNoticeRequest body) {
        return relayService.pushDesktopNotice(
                device.getUserId(), device.getId(),
                body == null ? null : body.id(),
                body == null ? null : body.titlePayload(),
                body == null ? "" : body.bodyPayload(),
                body != null && body.encrypted());
    }

    @GetMapping("/jobs")
    public JobListResponse listJobs(@RequestAttribute("device") DeviceDO device,
                                    @RequestParam(value = "limit", defaultValue = "30") int limit) {
        return relayService.listJobs(device.getUserId(), limit);
    }

    @GetMapping("/pending")
    public JobListResponse listPending(@RequestAttribute("device") DeviceDO device,
                                       @RequestParam(value = "limit", defaultValue = "10") int limit) {
        return relayService.listPending(device.getUserId(), limit);
    }

    @GetMapping("/wait")
    public DeferredResult<RelayWaitResponse> waitUpdates(
            @RequestAttribute("device") DeviceDO device,
            @RequestParam(value = "since", defaultValue = "0") long since,
            @RequestParam(value = "role", defaultValue = "desktop") String role) {
        return relayService.waitUpdates(device.getUserId(), Math.max(0L, since), role);
    }

    @PostMapping("/jobs/{id}/claim")
    public RelayJobDto claim(@RequestAttribute("device") DeviceDO device,
                             @PathVariable("id") String id) {
        return relayService.claimJob(device.getUserId(), device.getId(), id);
    }

    @PostMapping("/jobs/{id}/result")
    public RelayJobDto submitResult(@RequestAttribute("device") DeviceDO device,
                                    @PathVariable("id") String id,
                                    @RequestBody ResultRequest body) {
        return relayService.submitResult(
                device.getUserId(), device.getId(), id,
                body == null ? "done" : body.status(),
                body == null ? "" : body.payload(),
                body != null && body.encrypted(),
                body == null ? "" : body.error());
    }
}
