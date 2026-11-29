package com.bs.approval.infrastructure.system;

import com.bs.approval.domain.system.DatabaseProbe;
import com.bs.approval.domain.system.DatabaseStatus;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("!mysql")
public class UnconfiguredDatabaseProbe implements DatabaseProbe {
    @Override
    public DatabaseStatus check() {
        return DatabaseStatus.NOT_CONFIGURED;
    }
}
