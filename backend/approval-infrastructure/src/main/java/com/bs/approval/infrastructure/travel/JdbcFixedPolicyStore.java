package com.bs.approval.infrastructure.travel;

import com.bs.approval.domain.travel.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("mysql")
public class JdbcFixedPolicyStore implements FixedPolicyStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public JdbcFixedPolicyStore(JdbcTemplate jdbc,ObjectMapper json) { this.jdbc=jdbc; this.json=json; }
    @Override public Configuration current() {
        long version=jdbc.queryForObject("SELECT version_id FROM current_travel_rule WHERE id=1",Long.class);
        var groups=jdbc.query("SELECT role_code,decision_mode,participant_ids FROM fixed_rule_group WHERE rule_version=? ORDER BY role_code",(rs,row)-> {
            try { return new Group(rs.getString(1),rs.getString(2),Arrays.asList(json.readValue(rs.getString(3),Long[].class))); }
            catch(JsonProcessingException failure) { throw new IllegalStateException("配置读取失败",failure); }
        },version);
        return new Configuration(version,groups);
    }
    @Override public Configuration publish(long actor,long expected,List<Group> groups,String reason) {
        long current=jdbc.queryForObject("SELECT version_id FROM current_travel_rule WHERE id=1 FOR UPDATE",Long.class);
        if(current!=expected) throw ApprovalRules.conflict("当前规则版本已变化");
        var people=new TreeSet<Long>(); groups.forEach(group->people.addAll(group.additionalApproverIds()));
        for(long person:people) {
            var states=jdbc.queryForList("SELECT status FROM user_account WHERE id=? FOR SHARE",String.class,person);
            var roles=jdbc.queryForList("SELECT r.role_code FROM user_role ur JOIN `role` r ON r.id=ur.role_id WHERE ur.user_id=? AND r.status='ACTIVE' FOR SHARE",String.class,person);
            if(states.isEmpty() || !states.getFirst().equals("ACTIVE") || groups.stream().anyMatch(group->group.additionalApproverIds().contains(person) && !roles.contains(group.roleCode()))) {
                throw ApprovalRules.conflict("组成员必须为在用用户且拥有对应岗位");
            }
        }
        jdbc.update("""
                INSERT INTO travel_rule_version(threshold_cents,finance_user_id,leader_user_id)
                SELECT threshold_cents,finance_user_id,leader_user_id FROM travel_rule_version WHERE id=?
                """,current);
        long version=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        jdbc.update("INSERT INTO travel_approver_substitute SELECT ?,original_user_id,substitute_user_id FROM travel_approver_substitute WHERE rule_version=?",version,current);
        for(var group:groups) {
            try { jdbc.update("INSERT INTO fixed_rule_group VALUES (?,?,?,?)",version,group.roleCode(),group.mode(),json.writeValueAsString(group.additionalApproverIds())); }
            catch(JsonProcessingException failure) { throw new IllegalStateException("配置保存失败",failure); }
        }
        jdbc.update("UPDATE current_travel_rule SET version_id=? WHERE id=1",version);
        jdbc.update("INSERT INTO fixed_rule_audit(actor_id,previous_version,published_version,reason) VALUES (?,?,?,?)",actor,current,version,reason);
        return new Configuration(version,List.copyOf(groups));
    }
}
