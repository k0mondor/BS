package com.bs.approval.domain.travel;

public class StorageFailure extends RuntimeException {
    public StorageFailure(Throwable cause) { super("附件存储暂不可用", cause); }
}
