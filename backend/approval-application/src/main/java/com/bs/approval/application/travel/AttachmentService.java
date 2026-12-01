package com.bs.approval.application.travel;

import com.bs.approval.domain.travel.Attachment;
import com.bs.approval.domain.travel.Digests;
import com.bs.approval.domain.travel.PrivateFiles;
import com.bs.approval.domain.travel.StorageFailure;
import com.bs.approval.domain.travel.TravelFailure;
import com.bs.approval.domain.travel.UploadRules;
import com.bs.approval.domain.travel.WorkflowStore;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@Profile("mysql")
public class AttachmentService {
    private static final System.Logger LOG = System.getLogger(AttachmentService.class.getName());
    private final TravelAccess access;
    private final WorkflowStore workflow;
    private final PrivateFiles files;
    private final com.bs.approval.domain.business.BusinessStore applications;
    private final long maxFileBytes;
    private final int maxCount;
    private final long maxTotalBytes;

    public AttachmentService(TravelAccess access, WorkflowStore workflow, PrivateFiles files,
            com.bs.approval.domain.business.BusinessStore applications,
            @Value("${approval.files.max-file-bytes:10485760}") long maxFileBytes,
            @Value("${approval.files.max-count:20}") int maxCount,
            @Value("${approval.files.max-total-bytes:52428800}") long maxTotalBytes) {
        if (maxFileBytes < 1 || maxFileBytes > Integer.MAX_VALUE || maxCount < 1 || maxTotalBytes < maxFileBytes) {
            throw new IllegalArgumentException("附件限额配置无效");
        }
        this.applications = applications;
        this.access = access;
        this.workflow = workflow;
        this.files = files;
        this.maxFileBytes = maxFileBytes;
        this.maxCount = maxCount;
        this.maxTotalBytes = maxTotalBytes;
    }

    @Transactional
    public Uploaded upload(String session, String username, String applicationId, long version,
            String name, String type, byte[] content) {
        UploadRules.validate(name, type, content, maxFileBytes);
        var actor = access.writer(session, username);
        var draft = applications.lockOwned(applicationId, actor.id());
        com.bs.approval.application.business.BusinessService.editable(draft, version);
        var existing = workflow.attachments(applicationId);
        long total = existing.stream().mapToLong(Attachment::sizeBytes).sum();
        if (existing.size() >= maxCount || content.length > maxTotalBytes - total) {
            throw new TravelFailure(TravelFailure.Kind.CONFLICT, "附件数量或总大小超过限额");
        }
        String id = UUID.randomUUID().toString();
        var attachment = new Attachment(id, applicationId, name, type.toLowerCase(java.util.Locale.ROOT),
                content.length, Digests.sha256(content));
        // 文件与数据库不能共用事务。回滚时清理文件；提交后保留不可变内容。
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    try { files.delete(id); }
                    catch (StorageFailure failure) { LOG.log(System.Logger.Level.WARNING, "回滚附件清理失败，需核对孤立文件: " + id); }
                }
            }
        });
        files.write(id, content);
        workflow.addAttachment(attachment, actor.id());
        workflow.bumpDraft(applicationId, version);
        return new Uploaded(attachment, version + 1);
    }

    @Transactional
    public long remove(String session, String username, String applicationId, String attachmentId, long version) {
        var actor = access.writer(session, username);
        com.bs.approval.application.business.BusinessService.editable(applications.lockOwned(applicationId, actor.id()), version);
        var attachment = workflow.attachment(attachmentId).orElseThrow(AttachmentService::notFound);
        if (!applicationId.equals(attachment.applicationId())) throw notFound();
        workflow.removeAttachment(attachmentId);
        workflow.bumpDraft(applicationId, version);
        // 留下墓碑，由清理任务重试物理删除，避免回滚或存储故障丢失有效文件。
        return version + 1;
    }

    @Transactional(readOnly = true)
    public List<Attachment> list(String session, String username, String applicationId) {
        var actor = access.reader(session, username);
        applications.accessible(applicationId, actor.id()).orElseThrow(AttachmentService::notFound);
        return workflow.attachments(applicationId);
    }

    @Transactional(readOnly = true)
    public Download download(String session, String username, String attachmentId) {
        var actor = access.reader(session, username);
        var attachment = workflow.attachment(attachmentId).orElseThrow(AttachmentService::notFound);
        applications.accessible(attachment.applicationId(), actor.id()).orElseThrow(AttachmentService::notFound);
        byte[] bytes = files.read(attachmentId);
        if (bytes.length != attachment.sizeBytes() || !Digests.sha256(bytes).equals(attachment.sha256())) {
            throw new StorageFailure(new IllegalStateException("附件内容校验失败"));
        }
        return new Download(attachment, bytes);
    }

    private static TravelFailure notFound() { return new TravelFailure(TravelFailure.Kind.NOT_FOUND, "附件不存在"); }
    public record Uploaded(Attachment attachment, long version) {}
    public record Download(Attachment attachment, byte[] content) {
        @Override public String toString() { return "Download[redacted]"; }
    }
}
