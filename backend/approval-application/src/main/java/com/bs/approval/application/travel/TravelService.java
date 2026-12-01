package com.bs.approval.application.travel;

import com.bs.approval.domain.identity.AccountStatus;
import com.bs.approval.domain.identity.AuthFailure;
import com.bs.approval.domain.identity.SessionStore;
import com.bs.approval.domain.identity.UserAccount;
import com.bs.approval.domain.travel.TravelDraft;
import com.bs.approval.domain.travel.TravelFailure;
import com.bs.approval.domain.travel.TravelStore;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 每个用例明确归属与事务边界；管理员也不能绕过个人申请权限。 */
@Service
@Profile("mysql")
public class TravelService {
    private static final Set<String> STATUSES = Set.of("DRAFT", "IN_REVIEW", "APPROVED", "REJECTED", "WITHDRAWN");
    private final TravelStore store;
    private final SessionStore sessions;

    public TravelService(TravelStore store, SessionStore sessions) {
        this.store = store;
        this.sessions = sessions;
    }

    @Transactional
    public TravelStore.Detail create(String sessionId, String username, TravelDraft draft) {
        var actor = writer(sessionId, username);
        requireDraft(draft);
        String id = UUID.randomUUID().toString();
        store.create(id, actor.id(), actor.departmentId(), draft);
        return owned(id, actor.id());
    }

    @Transactional
    public TravelStore.Detail update(String sessionId, String username, String id, long version, TravelDraft draft) {
        var actor = writer(sessionId, username);
        requireVersion(version);
        requireDraft(draft);
        owned(id, actor.id());
        // 数据库条件更新是最终裁决，不能只依赖前面的读取检查。
        if (!store.update(id, actor.id(), version, draft)) throw conflict();
        return owned(id, actor.id());
    }

    @Transactional
    public void delete(String sessionId, String username, String id, long version) {
        var actor = writer(sessionId, username);
        requireVersion(version);
        owned(id, actor.id());
        if (!store.delete(id, actor.id(), version)) throw conflict();
    }

    @Transactional(readOnly = true)
    public TravelStore.Detail detail(String sessionId, String username, String id) {
        return owned(id, reader(sessionId, username).id());
    }

    @Transactional(readOnly = true)
    public Page list(String sessionId, String username, String status, int page, int size) {
        var actor = reader(sessionId, username);
        if (page < 1 || page > 10000 || size < 1 || size > 100
                || (status != null && !STATUSES.contains(status))) {
            throw new TravelFailure(TravelFailure.Kind.INVALID, "分页或状态参数无效");
        }
        var rows = store.listOwned(actor.id(), status, (page - 1) * size, size + 1);
        return new Page(List.copyOf(rows.subList(0, Math.min(size, rows.size()))), page, size, rows.size() > size);
    }

    private TravelStore.Detail owned(String id, long ownerId) {
        if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new TravelFailure(TravelFailure.Kind.INVALID, "申请 ID 无效");
        }
        // 不存在和无权访问统一为 404，避免暴露其他人的申请。
        return store.findOwned(id, ownerId).orElseThrow(() ->
                new TravelFailure(TravelFailure.Kind.NOT_FOUND, "申请不存在"));
    }

    private UserAccount reader(String sessionId, String username) {
        return sessions.current(sessionId, username, false).orElseThrow(AuthFailure::new);
    }

    private UserAccount writer(String sessionId, String username) {
        var actor = sessions.current(sessionId, username, true).orElseThrow(AuthFailure::new);
        if (actor.status() != AccountStatus.ACTIVE || actor.departmentId() == null
                || !actor.roleCodes().contains("EMPLOYEE") || !store.activeDepartment(actor.departmentId())) {
            throw new TravelFailure(TravelFailure.Kind.FORBIDDEN, "需要在用员工账号及已确认的有效部门");
        }
        return actor;
    }

    private static void requireDraft(TravelDraft draft) {
        if (draft == null) throw new TravelFailure(TravelFailure.Kind.INVALID, "草稿内容缺失");
    }

    private static void requireVersion(long version) {
        if (version < 0 || version == Long.MAX_VALUE) {
            throw new TravelFailure(TravelFailure.Kind.INVALID, "版本号无效");
        }
    }

    private static TravelFailure conflict() {
        return new TravelFailure(TravelFailure.Kind.CONFLICT, "申请已被修改或不再是草稿，请重新获取");
    }

    public record Page(List<TravelStore.Summary> items, int page, int size, boolean hasNext) {}
}
