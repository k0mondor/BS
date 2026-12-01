package com.bs.approval.application.travel;

import com.bs.approval.domain.travel.PrivateFiles;
import com.bs.approval.domain.travel.StorageFailure;
import com.bs.approval.domain.travel.WorkflowStore;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 墓碑不会重新绑定；物理删除幂等，失败保留记录等待下次重试。 */
@Service
@Profile("mysql")
public class AttachmentCleanup {
    private final WorkflowStore workflow;
    private final PrivateFiles files;

    public AttachmentCleanup(WorkflowStore workflow, PrivateFiles files) {
        this.workflow = workflow;
        this.files = files;
    }

    public int clean() {
        int removed = 0;
        for (String id : workflow.garbageFiles(100)) {
            try {
                files.delete(id);
                workflow.forgetGarbage(id);
                removed++;
            } catch (StorageFailure failure) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "附件清理失败，将重试: " + id);
            }
        }
        return removed;
    }
}
