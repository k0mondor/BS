package com.bs.approval.domain.travel;

import java.util.List;
import java.util.Optional;

/** 由应用用例控制事务和锁顺序；数据库端口只负责读取或保存事实。 */
public interface WorkflowStore {
    TravelStore.Detail lockOwned(String applicationId, long ownerId);
    Optional<TravelStore.Detail> accessible(String applicationId, long userId);
    String departmentName(long departmentId);
    List<Attachment> attachments(String applicationId);
    Optional<Attachment> attachment(String id);
    void addAttachment(Attachment attachment, long ownerId);
    void removeAttachment(String id);
    void bumpDraft(String applicationId, long expectedVersion);
    List<String> garbageFiles(int limit);
    void forgetGarbage(String id);

    Optional<Submitted> claim(long ownerId, String key, String payloadHash, String applicationId);
    Route resolveRoute(long ownerId, long departmentId, long budgetCents);
    Route resolveBusinessRoute(long ownerId,long departmentId,long totalCents,boolean overBudget);
    Submitted submitPrepared(long ownerId,long departmentId,String ownerName,String applicationId,
            long version,Route route,Object business,String eventType);
    Submitted submit(long ownerId, long departmentId, String ownerName, String departmentName,
            TravelStore.Detail draft, Route route, List<Attachment> attachments);
    void complete(long ownerId, String key, Submitted result);
    Optional<Snapshot> snapshot(String applicationId);

    record Member(String id,String name) {}
    record Node(int sequence, String roleCode, String approverId, String approverName, boolean substituted,
                String decisionMode,List<Member> participants) {
        public Node(int sequence,String roleCode,String approverId,String approverName,boolean substituted) {
            this(sequence,roleCode,approverId,approverName,substituted,"SINGLE",List.of(new Member(approverId,approverName)));
        }
    }
    record Route(String ruleVersion, long thresholdCents, List<Node> nodes) {}
    record Submitted(String applicationId, long version, String status, String firstTaskId, int nodeCount) {}
    record Snapshot(String applicationId, String ruleVersion, String businessJson, String routeJson, String sha256) {}
}
