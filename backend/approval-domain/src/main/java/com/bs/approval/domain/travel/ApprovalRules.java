package com.bs.approval.domain.travel;

import java.util.List;

/** 顺序审批的纯业务约束；持有申请锁后仍须校验客户端看到的版本。 */
public final class ApprovalRules {
    private ApprovalRules() {}

    public static void requireInReview(ApprovalStore.Application application, long expectedVersion) {
        if (!"IN_REVIEW".equals(application.status()) || application.version() != expectedVersion) {
            throw conflict("申请状态或版本已变化，请刷新后重试");
        }
    }

    public static ApprovalStore.Task requireCurrent(ApprovalStore.Application application,
            List<ApprovalStore.Task> tasks, String taskId, long actorId, long expectedTaskVersion) {
        var current = tasks.stream().filter(task -> task.id().equals(taskId)).findFirst().orElseThrow(() -> conflict("任务不存在"));
        if (!current.participants().contains(actorId) || application.ownerId() == actorId) {
            throw new TravelFailure(TravelFailure.Kind.FORBIDDEN, "只能办理分配给自己的任务且禁止自审");
        }
        if (!"PENDING".equals(current.status()) || current.version() != expectedTaskVersion) throw conflict("任务已变化或尚未激活");
        for (var task : tasks) {
            if (task.sequence() < current.sequence() && !"APPROVED".equals(task.status())) throw conflict("前置节点尚未通过");
            if (task.sequence() > current.sequence() && !"WAITING".equals(task.status())) throw conflict("后续节点状态异常");
        }
        return current;
    }

    public static TravelFailure conflict(String message) { return new TravelFailure(TravelFailure.Kind.CONFLICT, message); }
}
