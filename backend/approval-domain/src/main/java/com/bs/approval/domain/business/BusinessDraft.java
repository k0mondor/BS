package com.bs.approval.domain.business;

public sealed interface BusinessDraft permits PurchaseDraft, ReimbursementDraft {
    String title();
    long totalCents();
    void validateSubmission();
}
