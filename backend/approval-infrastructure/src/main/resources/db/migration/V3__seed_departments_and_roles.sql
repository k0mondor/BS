-- 基础字典数据，不包含用户和密码。
INSERT INTO department (code, name) VALUES
    ('RD', '研发部'), ('MARKETING', '市场部'), ('FINANCE', '财务部');

INSERT INTO `role` (role_code, name) VALUES
    ('EMPLOYEE', '普通员工'),
    ('DEPARTMENT_MANAGER', '部门负责人'),
    ('FINANCE_APPROVER', '财务审批人'),
    ('COMPANY_LEADER', '企业负责人'),
    ('SYSTEM_ADMIN', '系统管理员');
