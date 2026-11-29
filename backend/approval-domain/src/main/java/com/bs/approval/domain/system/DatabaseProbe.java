package com.bs.approval.domain.system;

/** 业务内部只依赖探测接口，不依赖 JDBC 或 MySQL。 */
public interface DatabaseProbe {
    DatabaseStatus check();
}
