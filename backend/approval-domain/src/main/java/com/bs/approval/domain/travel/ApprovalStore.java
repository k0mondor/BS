package com.bs.approval.domain.travel;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ApprovalStore {
    enum Action { APPROVE, REJECT, WITHDRAW }
    record Application(String id, long ownerId, String status, long version) {}
    record Task(String id, String applicationId, int sequence, String roleCode, long approverId, String status, long version,
                String mode, java.util.Set<Long> participants) {
        public Task(String id,String applicationId,int sequence,String roleCode,long approverId,String status,long version) {
            this(id,applicationId,sequence,roleCode,approverId,status,version,"SINGLE",java.util.Set.of(approverId));
        }
        public Task { participants=java.util.Set.copyOf(participants); }
    }
    record Result(String operationId, String applicationId, long applicationVersion, String status,
            String taskId, Long taskVersion, String nextTaskId) {}
    record TaskView(String id, String applicationId, String number, String title, String roleCode, int sequence,
            String status, long version, String applicationStatus, long applicationVersion,
            Instant activatedAt, Instant completedAt, String comment, String applicationType, String decisionMode) {}
    record History(String id, String taskId, String actorId, String actorName, String action, String comment,
            String afterStatus, Long applicationVersion, Instant createdAt) {}
    record Notification(String id, String applicationId, String number, String title,
            String eventType, Instant createdAt, Instant readAt, String applicationType) {}

    Optional<Task> assignedTask(String taskId, long actorId);
    boolean ownedApplication(String applicationId, long actorId);
    Optional<Task> followingTask(Task task);
    void lockApprover(Task task);
    Optional<Result> claim(long actorId, Action action, String key, String payloadHash);
    Application lockApplication(String applicationId);
    List<Task> lockTasks(String applicationId);
    void finishTask(Task task, long actorId, Action action, String comment);
    void activate(Task task);
    void bumpPending(Task task);
    void cancelUnfinished(String applicationId);
    void changeApplication(Application application, String nextStatus);
    void history(Application application, String taskId, long actorId, String actorName, Action action,
            String comment, String nextStatus);
    void notify(long recipientId, String applicationId, String eventType, String eventKey);
    void event(Action action, Result result, List<String> recipients);
    void complete(long actorId, Action action, String key, Result result);

    List<TaskView> tasks(long actorId, String box, int offset, int limit);
    Optional<TaskView> taskView(String taskId, long actorId);
    List<History> history(String applicationId, int offset, int limit);
    List<Notification> notifications(long recipientId, boolean unreadOnly, int offset, int limit);
    long unreadCount(long recipientId);
    Instant markRead(String notificationId, long recipientId);
}
