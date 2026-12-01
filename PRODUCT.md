# 企业审批系统

<!-- impeccable:product-schema 1 -->

## Platform

web

## Users

员工查看本人申请和待办；部门负责人查看本部门汇总。默认进入“我的申请与待办”，由用户在本次开发中确认。

## Product Purpose

提供采购、差旅、报销的申请、审批、材料和历史查询；统计帮助用户了解当前进度与按类型区分的批准金额。

## Capabilities and Constraints

React、TypeScript、Vite；Java 后端、MySQL 持久化。服务端执行权限检查。统计口径为北京时间提交日期、当前状态与按业务类型分别展示的已批准金额。当前新增范围为查询与统计页，其余业务表单页面后续开发。

## Brand Commitments

沿用用户已经确定的苹果网站式简单、干净方向，不使用 UI 组件库；中文界面，优先清晰、可读、易于操作。

## Evidence on Hand

仓库各批实现文档、数据库迁移和自动化测试。生产容量尚未测量，统计展示只使用真实接口数据；空数据必须明确展示，不能伪造经营数字。
