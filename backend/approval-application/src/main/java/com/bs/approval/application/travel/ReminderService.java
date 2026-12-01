package com.bs.approval.application.travel;

import com.bs.approval.domain.travel.ReminderStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("mysql")
public class ReminderService {
    private final ReminderStore store;
    private final ReminderCommands commands;
    private final int delay;
    private final int interval;
    public ReminderService(ReminderStore store,ReminderCommands commands,
            @Value("${approval.reminders.delay-seconds:86400}") int delay,
            @Value("${approval.reminders.interval-seconds:86400}") int interval) {
        if(delay<1 || interval<1 || delay>604800 || interval>604800) throw new IllegalArgumentException("催办时限无效");
        this.store=store; this.commands=commands; this.delay=delay; this.interval=interval;
    }
    public int scan() {
        int sent=0;
        for(var candidate:store.overdue(delay,interval)) sent+=LockRetry.run(()->commands.send(candidate,delay,interval));
        return sent;
    }
}
