package com.bs.approval.application.business;

import com.bs.approval.application.travel.TravelAccess;
import com.bs.approval.domain.business.*;
import com.bs.approval.domain.travel.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 复制是独立新事务：不修改原单、不复用原待办、材料或幂等提交记录。 */
@Service
@Profile("mysql")
public class CopyCommands {
    private final TravelAccess access;
    private final BusinessStore applications;
    private final TravelStore travel;
    private final CopyStore copies;

    public CopyCommands(TravelAccess access, BusinessStore applications, TravelStore travel, CopyStore copies) {
        this.access = access;
        this.applications = applications;
        this.travel = travel;
        this.copies = copies;
    }

    @Transactional
    public CopyStore.Result copy(String session, String username, String originalId, long expectedVersion, String key) {
        if (originalId == null || expectedVersion < 0 || expectedVersion == Long.MAX_VALUE
                || key == null || !key.matches("[A-Za-z0-9._:-]{8,128}")) {
            throw BusinessRules.invalid("申请 ID、版本或幂等键无效");
        }
        BusinessRules.id(originalId);
        var actor = access.writer(session, username);
        // 先进行归属检查，避免幂等表的外键错误泄露不存在/他人记录。
        var visible = applications.accessible(originalId, actor.id()).orElseThrow(CopyCommands::notFound);
        if (visible.ownerId() != actor.id()) throw notFound();
        String digest = Digests.sha256(("COPY\n" + originalId + "\n" + expectedVersion).getBytes(StandardCharsets.UTF_8));
        var replay = copies.claim(actor.id(), key, digest, originalId);
        if (replay.isPresent()) return replay.get();

        var original = applications.lockOwned(originalId, actor.id());
        if (!Set.of("REJECTED", "WITHDRAWN").contains(original.status()) || original.version() != expectedVersion) {
            throw new TravelFailure(TravelFailure.Kind.CONFLICT, "仅可复制最新版本的已驳回或已撤回申请");
        }
        String id = UUID.randomUUID().toString();
        String number;
        if ("TRAVEL".equals(original.type())) {
            var draft = travel.findOwned(originalId, actor.id()).orElseThrow(CopyCommands::notFound).draft();
            travel.create(id, actor.id(), actor.departmentId(), draft);
            number = "TR-" + id;
        } else {
            var type = BusinessStore.Type.valueOf(original.type());
            BusinessDraft draft = withoutOldAttachments(applications.detail(originalId, type).draft());
            applications.create(id, type, actor.id(), actor.departmentId(), draft);
            number = (type == BusinessStore.Type.PURCHASE ? "PO-" : "RE-") + id;
        }
        copies.link(id, originalId);
        var result = new CopyStore.Result(originalId, id, original.type(), number, 0, "DRAFT");
        copies.complete(actor.id(), key, result);
        return result;
    }

    private static BusinessDraft withoutOldAttachments(BusinessDraft draft) {
        if (draft instanceof PurchaseDraft purchase) {
            var quotes = purchase.quotes().stream().map(quote -> new PurchaseDraft.Quote(quote.id(), quote.supplier(),
                    quote.quotedOn(), quote.amountCents(), quote.basis(), quote.online(), quote.purchaseUrl(), List.of())).toList();
            return new PurchaseDraft(purchase.title(), purchase.reason(), purchase.expectedArrival(), purchase.project(),
                    purchase.budgetLimitCents(), purchase.notes(), purchase.lines(), quotes, purchase.selectedQuoteId(),
                    purchase.selectionReason(), purchase.singleSourceReason(), purchase.overBudgetReason());
        }
        var reimbursement = (ReimbursementDraft) draft;
        var expenses = reimbursement.expenses().stream().map(expense -> new ReimbursementDraft.Expense(expense.id(),
                expense.type(), expense.occurredOn(), expense.purpose(), expense.amountCents(), expense.receiptNumber(),
                List.of(), expense.withoutReceipt(), expense.noReceiptReason())).toList();
        // 不自动把有票费用变成无票例外，必须重新添加材料或由用户明确修改。
        return new ReimbursementDraft(reimbursement.title(), reimbursement.description(), reimbursement.linkedApplicationId(),
                reimbursement.independentReason(), reimbursement.notes(), expenses);
    }

    private static TravelFailure notFound() { return new TravelFailure(TravelFailure.Kind.NOT_FOUND, "申请不存在"); }
}
