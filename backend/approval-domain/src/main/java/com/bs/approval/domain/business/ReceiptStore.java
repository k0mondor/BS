package com.bs.approval.domain.business;

import java.util.List;

public interface ReceiptStore {
    record Identity(String kind,String fingerprint) implements Comparable<Identity> {
        @Override public int compareTo(Identity other) { int kindOrder=kind.compareTo(other.kind); return kindOrder==0?fingerprint.compareTo(other.fingerprint):kindOrder; }
    }
    record Hit(String kind,String matchedApplicationId) {}
    void lock(List<Identity> identities);
    void record(String applicationId,long ownerId,List<Identity> identities);
    List<Hit> hits(String applicationId);
    long count(String applicationId);
}
