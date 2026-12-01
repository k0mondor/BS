package com.bs.approval.application.business;

import com.bs.approval.application.travel.LockRetry;
import com.bs.approval.domain.business.CopyStore;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("mysql")
public class CopyService {
    private final CopyCommands commands;
    public CopyService(CopyCommands commands) { this.commands = commands; }
    public CopyStore.Result copy(String session, String username, String id, long version, String key) {
        return LockRetry.run(() -> commands.copy(session, username, id, version, key));
    }
}
