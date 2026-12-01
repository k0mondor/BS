package com.bs.approval.application.travel;

import com.bs.approval.domain.travel.ApprovalStore;
import com.bs.approval.domain.travel.TravelFailure;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 事务外组织有限重试；查询保持有界分页，不逐条追加业务查询。 */
@Service
@Profile("mysql")
public class ApprovalService {
    private final ApprovalCommands commands;
    private final ApprovalStore store;
    private final TravelAccess access;
    private final com.bs.approval.domain.business.BusinessStore applications;

    public ApprovalService(ApprovalCommands commands, ApprovalStore store, TravelAccess access, com.bs.approval.domain.business.BusinessStore applications) {
        this.applications = applications;
        this.commands = commands;
        this.store = store;
        this.access = access;
    }

    public ApprovalStore.Result decide(String session, String username, String id, ApprovalStore.Action action,
            long applicationVersion, long taskVersion, String comment, String key) {
        return LockRetry.run(() -> commands.decide(session, username, id, action, applicationVersion, taskVersion, comment, key));
    }

    public ApprovalStore.Result withdraw(String session, String username, String id, long version, String comment, String key) {
        return LockRetry.run(() -> commands.withdraw(session, username, id, version, comment, key));
    }

    @Transactional(readOnly = true)
    public Page<ApprovalStore.TaskView> tasks(String session, String username, String box, int page, int size) {
        validatePage(page, size);
        if (!Set.of("PENDING", "DONE", "CANCELLED").contains(box)) throw invalid("任务分类无效");
        long actor = access.reader(session, username).id();
        return page(store.tasks(actor, box, (page - 1) * size, size + 1), page, size);
    }

    @Transactional(readOnly = true)
    public ApprovalStore.TaskView task(String session, String username, String id) {
        long actor = access.reader(session, username).id();
        return store.taskView(id, actor).orElseThrow(() -> new TravelFailure(TravelFailure.Kind.NOT_FOUND, "任务不存在"));
    }

    @Transactional(readOnly = true)
    public Page<ApprovalStore.History> history(String session, String username, String id, int page, int size) {
        validatePage(page, size);
        applications.accessible(id, access.reader(session, username).id()).orElseThrow(() -> new TravelFailure(TravelFailure.Kind.NOT_FOUND,"申请不存在"));
        return page(store.history(id, (page - 1) * size, size + 1), page, size);
    }

    static void validatePage(int page, int size) {
        if (page < 1 || page > 10000 || size < 1 || size > 100) throw invalid("分页参数无效");
    }

    static <T> Page<T> page(List<T> rows, int page, int size) {
        return new Page<>(List.copyOf(rows.subList(0, Math.min(size, rows.size()))), page, size, rows.size() > size);
    }

    private static TravelFailure invalid(String message) { return new TravelFailure(TravelFailure.Kind.INVALID, message); }
    public record Page<T>(List<T> items, int page, int size, boolean hasNext) {}
}
