package com.bs.approval.domain.travel;

import java.util.List;
import java.util.Set;

public interface FixedPolicyStore {
    record Group(String roleCode,String mode,List<Long> additionalApproverIds) {
        public Group {
            if(roleCode==null || mode==null || !Set.of("DEPARTMENT_MANAGER","FINANCE_APPROVER","COMPANY_LEADER").contains(roleCode)
                    || !Set.of("ALL","ANY").contains(mode) || additionalApproverIds==null
                    || additionalApproverIds.isEmpty() || additionalApproverIds.size()>9
                    || additionalApproverIds.stream().anyMatch(id->id==null || id<1)
                    || new java.util.HashSet<>(additionalApproverIds).size()!=additionalApproverIds.size()) {
                throw new TravelFailure(TravelFailure.Kind.INVALID,"多人审批岗位、模式或人员配置无效");
            }
            additionalApproverIds=List.copyOf(additionalApproverIds);
        }
    }
    record Configuration(long version,List<Group> groups) {}
    Configuration current();
    Configuration publish(long actorId,long expectedVersion,List<Group> groups,String reason);
}
