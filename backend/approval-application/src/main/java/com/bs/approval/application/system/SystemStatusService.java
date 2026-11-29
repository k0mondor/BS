package com.bs.approval.application.system;

import com.bs.approval.domain.system.DatabaseProbe;
import com.bs.approval.domain.system.DatabaseStatus;
import org.springframework.stereotype.Service;

@Service
public class SystemStatusService {
    private final DatabaseProbe databaseProbe;

    public SystemStatusService(DatabaseProbe databaseProbe) {
        this.databaseProbe = databaseProbe;
    }

    public SystemStatus getStatus() {
        return new SystemStatus("approval-api", databaseProbe.check());
    }

    public record SystemStatus(String service, DatabaseStatus database) {}
}
