package com.goodybox.sync.relay;

import java.util.List;

/** 手机远程派活中继 API DTO 集合 */
public final class RelayDtos {

    private RelayDtos() {}

    public record CreateJobRequest(String id, String payload, boolean encrypted) {}

    public record PushNoticeRequest(String id, String titlePayload, String bodyPayload, boolean encrypted) {}

    public record ResultRequest(String status, String payload, boolean encrypted, String error) {}

    public record RelayJobDto(
            String id,
            String status,
            boolean encrypted,
            String commandPayload,
            String resultPayload,
            String errorMsg,
            long sourceDeviceId,
            long workerDeviceId,
            long createdAt,
            long updatedAt,
            long expiresAt) {}

    public record JobListResponse(List<RelayJobDto> jobs, long latestUpdatedAt) {}

    public record RelayWaitResponse(long latestUpdatedAt, int pendingCount) {}
}
