package com.bs.approval.application.travel;

import com.bs.approval.domain.travel.ApprovalRules;
import com.bs.approval.domain.travel.ApprovalStore;
import com.bs.approval.domain.travel.ApprovalStore.Action;
import com.bs.approval.domain.travel.Digests;
import com.bs.approval.domain.travel.TravelFailure;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 单次办理事务；重试由外层独立 bean 调用，保证每次尝试都有全新事务。 */
@Service
@Profile("mysql")
public class ApprovalCommands {
    private final TravelAccess access;
    private final ApprovalStore store;
    private final com.bs.approval.domain.travel.GroupStore groups;

    public ApprovalCommands(TravelAccess access, ApprovalStore store,com.bs.approval.domain.travel.GroupStore groups) {
        this.groups=groups;
        this.access = access;
        this.store = store;
    }

    @Transactional
    public ApprovalStore.Result decide(String session, String username, String taskId, Action action,
            long applicationVersion, long taskVersion, String comment, String key) {
        if (action != Action.APPROVE && action != Action.REJECT) throw invalid("办理动作无效");
        validate(taskId, applicationVersion, key);
        requireVersion(taskVersion);
        String normalized = comment(comment, action == Action.REJECT);
        var actor = access.writer(session, username);
        var assigned = store.assignedTask(taskId, actor.id()).orElseThrow(() -> notFound("任务不存在"));
        if (!actor.roleCodes().contains(assigned.roleCode())) throw new TravelFailure(TravelFailure.Kind.FORBIDDEN, "当前账号已无该岗位授权");
        var replay = store.claim(actor.id(), action, key, digest(action, taskId, applicationVersion, taskVersion, normalized));
        if (replay.isPresent()) return replay.get();

        var candidate = action == Action.APPROVE ? store.followingTask(assigned) : java.util.Optional.<ApprovalStore.Task>empty();
        candidate.ifPresent(store::lockApprover);
        var application = store.lockApplication(assigned.applicationId());
        ApprovalRules.requireInReview(application, applicationVersion);
        var tasks = store.lockTasks(application.id());
        var current = ApprovalRules.requireCurrent(application, tasks, taskId, actor.id(), taskVersion);
        if (!actor.roleCodes().contains(current.roleCode())) throw new TravelFailure(TravelFailure.Kind.FORBIDDEN, "当前账号已无该岗位授权");
        var next = action == Action.APPROVE ? tasks.stream().filter(task -> task.sequence() > current.sequence()).findFirst()
                : java.util.Optional.<ApprovalStore.Task>empty();
        if (next.isPresent() && (candidate.isEmpty() || !candidate.get().equals(next.get())
                || next.get().participants().contains(application.ownerId()))) throw ApprovalRules.conflict("下一节点分配已变化或存在自审");

        var outcome=groups.vote(current,actor.id(),action,normalized);
        if(!outcome.completed()) {
            store.bumpPending(current);
            store.changeApplication(application,"IN_REVIEW");
            var partial=new ApprovalStore.Result(UUID.randomUUID().toString(),application.id(),applicationVersion+1,"IN_REVIEW",taskId,taskVersion+1,null);
            store.history(application,taskId,actor.id(),actor.displayName(),action,normalized,"IN_REVIEW");
            store.notify(application.ownerId(),application.id(),"VOTE_RECORDED",partial.operationId());
            store.event(action,partial,List.of(Long.toString(application.ownerId())));
            store.complete(actor.id(),action,key,partial);
            return partial;
        }
        store.finishTask(current, actor.id(), action, normalized);
        String status;
        if (action == Action.REJECT) {
            store.cancelUnfinished(application.id());
            groups.cancelPending(application.id());
            status = "REJECTED";
        } else if (next.isPresent()) {
            store.activate(next.get());
            status = "IN_REVIEW";
        } else {
            status = "APPROVED";
        }
        store.changeApplication(application, status);
        var result = new ApprovalStore.Result(UUID.randomUUID().toString(), application.id(), applicationVersion + 1,
                status, taskId, taskVersion + 1, next.map(ApprovalStore.Task::id).orElse(null));
        store.history(application, taskId, actor.id(), actor.displayName(), action, normalized, status);
        String eventType = "IN_REVIEW".equals(status) ? "STEP_APPROVED" : "APPLICATION_" + status;
        store.notify(application.ownerId(), application.id(), eventType, result.operationId());
        var recipients=new java.util.ArrayList<String>(); recipients.add(Long.toString(application.ownerId()));
        if(next.isPresent()) for(long member:new java.util.TreeSet<>(next.get().participants())) {
            store.notify(member,application.id(),"TASK_ASSIGNED",next.get().id()); recipients.add(Long.toString(member));
        }
        store.event(action, result, recipients);
        store.complete(actor.id(), action, key, result);
        return result;
    }

    @Transactional
    public ApprovalStore.Result withdraw(String session, String username, String id, long version, String comment, String key) {
        validate(id, version, key);
        String normalized = comment(comment, false);
        var actor = access.writer(session, username);
        if (!store.ownedApplication(id, actor.id())) throw notFound("申请不存在");
        var replay = store.claim(actor.id(), Action.WITHDRAW, key, digest(Action.WITHDRAW, id, version, null, normalized));
        if (replay.isPresent()) return replay.get();
        var application = store.lockApplication(id);
        if (application.ownerId() != actor.id()) throw notFound("申请不存在");
        ApprovalRules.requireInReview(application, version);
        var tasks = store.lockTasks(id);
        var current = tasks.stream().filter(task -> "PENDING".equals(task.status())).toList();
        if (current.size() != 1) throw ApprovalRules.conflict("当前审批节点状态异常");
        store.cancelUnfinished(id);
        groups.cancelPending(id);
        store.changeApplication(application, "WITHDRAWN");
        var result = new ApprovalStore.Result(UUID.randomUUID().toString(), id, version + 1, "WITHDRAWN", null, null, null);
        store.history(application, null, actor.id(), actor.displayName(), Action.WITHDRAW, normalized, "WITHDRAWN");
        store.notify(actor.id(), id, "APPLICATION_WITHDRAWN", result.operationId());
        var recipients=new java.util.ArrayList<String>(); recipients.add(Long.toString(actor.id()));
        for(long member:new java.util.TreeSet<>(current.getFirst().participants())) {
            store.notify(member,id,"APPLICATION_WITHDRAWN",result.operationId()); recipients.add(Long.toString(member));
        }
        store.event(Action.WITHDRAW,result,recipients);
        store.complete(actor.id(), Action.WITHDRAW, key, result);
        return result;
    }

    private static String digest(Action action, String id, long applicationVersion, Long taskVersion, String comment) {
        return Digests.sha256((action.name() + "\n" + id + "\n" + applicationVersion + "\n" + taskVersion + "\n" + comment)
                .getBytes(StandardCharsets.UTF_8));
    }

    private static String comment(String comment, boolean required) {
        String value = comment == null ? "" : comment.strip();
        if (value.length() > 1000 || (required && value.isEmpty())) throw invalid("意见最多 1000 字符，驳回理由必填");
        return value;
    }

    private static void validate(String id, long version, String key) {
        requireVersion(version);
        if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                || key == null || !key.matches("[A-Za-z0-9._:-]{8,128}")) throw invalid("资源 ID 或幂等键无效");
    }

    private static void requireVersion(long version) {
        if (version < 0 || version == Long.MAX_VALUE) throw invalid("版本号无效");
    }

    private static TravelFailure invalid(String message) { return new TravelFailure(TravelFailure.Kind.INVALID, message); }
    private static TravelFailure notFound(String message) { return new TravelFailure(TravelFailure.Kind.NOT_FOUND, message); }
}
