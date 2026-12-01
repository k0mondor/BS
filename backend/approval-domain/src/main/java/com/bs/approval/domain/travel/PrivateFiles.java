package com.bs.approval.domain.travel;

public interface PrivateFiles {
    void write(String key, byte[] content);
    byte[] read(String key);
    void delete(String key);
}
