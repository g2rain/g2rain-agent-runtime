# 定时任务

> 日期：2026-12-12
> 详细设计见中央仓库 `spring-ai/foundation/S-schedule.md`。

## 调度方式

- 使用 db-scheduler（`db-scheduler-spring-boot-4-starter`）。业务表 `schedule_task` / `schedule_run` 是唯一事实来源；调度实例不存周期数据，下次时间在收口时按业务表重算。
- 两个任务 Bean：`g2rain-schedule-fire`（到点执行，实例 id = 任务主键）、`g2rain-schedule-sweep`（扫尾）。
- 死执行不复活：先把仍为 `RUNNING` 的记录收成中断，再按任务表推进。

## 执行流程

1. 到点：`fire` → 校验 `ACTIVE`、补跑宽限 → `execute`。
2. 插入 `RUNNING`（唯一键冲突则退出）；同任务另有 `RUNNING` → 本条 `SKIPPED(OVERLAP)`。
3. `markFired`；`ONCE` → `ENDED`。
4. `OwnerContextResolver` 复核创建者；身份失效 → 本条 `FAILED` 并暂停任务；其它异常 → 本条 `FAILED` 不暂停。
5. 创建者上下文放入无人值守标记后 `conversationService.send`；收口为 `DONE` / `WAITING` / `FAILED` 时发 `ScheduleRunFinished`。
6. 连续失败达上限 → 暂停（`SCHEDULE_FAILURES_EXCEEDED`）。

## 身份复核

- 调 Basis `GET /internal/user/principal`，仅后端上下文（不设 `applicationId`）。
- `send` 只在创建者上下文中执行；调度线程与扫尾只用 `@IgnoreIsolation` / `WithoutIsolation`。

## 配置项

前缀 `g2rain.agent.runtime.schedule`：`max-tasks-per-user`、`min-interval`、`misfire-grace`、`run-timeout`、`max-consecutive-failures`、`run-retention`、`sweep-interval`、`unread-max`。

db-scheduler：`polling-interval: 15s`、`delay-startup-until-context-ready: true`。

## 通知口子

- 发布 `ScheduleRunFinished`；`ScheduleNotifyDispatcher` 按渠道分发给 `ScheduleNotifier`。
- 第一期无渠道实现；接入时只加实现与配置，不动执行主流程。
