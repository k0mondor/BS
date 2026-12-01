package com.bs.approval.application.travel;

import com.bs.approval.domain.travel.Digests;
import com.bs.approval.domain.travel.PrivateFiles;
import com.bs.approval.domain.travel.StorageFailure;
import com.bs.approval.domain.travel.TravelDraft;
import com.bs.approval.domain.travel.TravelFailure;
import com.bs.approval.domain.travel.TravelStore;
import com.bs.approval.domain.travel.WorkflowStore;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("mysql")
public class SubmissionService {
    private final TravelAccess access;
    private final TravelStore travel;
    private final WorkflowStore workflow;
    private final PrivateFiles files;

    public SubmissionService(TravelAccess access, TravelStore travel, WorkflowStore workflow, PrivateFiles files) {
        this.access = access;
        this.travel = travel;
        this.workflow = workflow;
        this.files = files;
    }

    @Transactional
    public WorkflowStore.Submitted submit(String session, String username, String id, long expectedVersion, String key) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{8,128}") || id == null
                || !id.matches("[0-9a-f-]{36}") || expectedVersion < 0 || expectedVersion == Long.MAX_VALUE) {
            throw new TravelFailure(TravelFailure.Kind.INVALID, "提交 ID、版本或幂等键无效");
        }
        var actor = access.writer(session, username);
        String hash = Digests.sha256(("SUBMIT_TRAVEL\n" + id + "\n" + expectedVersion).getBytes(StandardCharsets.UTF_8));
        var replay = workflow.claim(actor.id(), key, hash, id);
        // 重放必须先于检查当前申请状态和版本；首次成功后版本已经改变。
        if (replay.isPresent()) return replay.get();
        var initial = travel.findOwned(id, actor.id()).orElseThrow(() ->
                new TravelFailure(TravelFailure.Kind.NOT_FOUND, "申请不存在"));
        TravelAccess.requireEditable(initial, expectedVersion);
        validateComplete(initial.draft());
        // 固定配置与审批人授权，再锁申请；并发草稿编辑由下面的版本复核裁决。
        var route = workflow.resolveRoute(actor.id(), actor.departmentId(), initial.draft().budgetCents());
        String departmentName = workflow.departmentName(actor.departmentId());
        var locked = workflow.lockOwned(id, actor.id());
        TravelAccess.requireEditable(locked, expectedVersion);
        var attachments = workflow.attachments(id);
        // 本批是有总量上限的本地文件；提交前核对可读性和摘要，损坏时保留草稿。
        for (var attachment : attachments) {
            byte[] bytes = files.read(attachment.id());
            if (bytes.length != attachment.sizeBytes() || !Digests.sha256(bytes).equals(attachment.sha256())) {
                throw new StorageFailure(new IllegalStateException("附件内容校验失败"));
            }
        }
        var result = workflow.submit(actor.id(), actor.departmentId(), actor.displayName(), departmentName, locked, route, attachments);
        workflow.complete(actor.id(), key, result);
        return result;
    }

    @Transactional(readOnly = true)
    public WorkflowStore.Snapshot snapshot(String session, String username, String id) {
        var actor = access.reader(session, username);
        access.readable(id, actor.id());
        return workflow.snapshot(id).orElseThrow(() -> new TravelFailure(TravelFailure.Kind.NOT_FOUND, "申请尚未提交"));
    }

    private static void validateComplete(TravelDraft draft) {
        if (draft.title() == null || draft.departure() == null || draft.destination() == null
                || draft.startAt() == null || draft.endAt() == null || draft.purpose() == null
                || draft.transport() == null || draft.budgetCents() == null) {
            throw new TravelFailure(TravelFailure.Kind.INVALID, "提交前请填写标题、地点、起止时间、目的、交通方式和预算");
        }
    }
}
