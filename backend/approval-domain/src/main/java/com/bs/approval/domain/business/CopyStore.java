package com.bs.approval.domain.business;

import java.util.Optional;

public interface CopyStore {
    record Result(String originalApplicationId, String applicationId, String applicationType,
                  String number, long version, String status) {}
    Optional<Result> claim(long ownerId, String key, String digest, String originalId);
    void complete(long ownerId, String key, Result result);
    void link(String applicationId, String originalId);
}
