package com.bs.approval.application.travel;

import com.bs.approval.domain.travel.ApprovalStore;
import java.time.Instant;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("mysql")
public class NotificationService {
    private final ApprovalStore store;
    private final TravelAccess access;

    public NotificationService(ApprovalStore store, TravelAccess access) {
        this.store = store;
        this.access = access;
    }

    @Transactional(readOnly = true)
    public ApprovalService.Page<ApprovalStore.Notification> list(String session, String username, boolean unreadOnly, int page, int size) {
        ApprovalService.validatePage(page, size);
        long recipient = access.reader(session, username).id();
        return ApprovalService.page(store.notifications(recipient, unreadOnly, (page - 1) * size, size + 1), page, size);
    }

    @Transactional(readOnly = true)
    public long unreadCount(String session, String username) {
        return store.unreadCount(access.reader(session, username).id());
    }

    @Transactional
    public Instant markRead(String session, String username, String id) {
        // 标记本人通知不要求业务岗位；会话锁避免与停用／退出操作交错。
        return store.markRead(id, access.sessionWriter(session, username).id());
    }
}
