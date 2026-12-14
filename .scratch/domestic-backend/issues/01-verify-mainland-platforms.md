# 01 接入已核验的中国大陆平台

Type: task
Status: needs-triage
Blocked by: none

## 待确认

选定面向中国大陆服务、以人民币计价的供应商，核对公开报价和官方租赁入口。国内版迁移将既有平台默认为未核验。选定后，可在登记新平台时通过 `POST /api/v1/admin/platforms` 提交 `mainlandChinaVerified: true`。已登记的平台通过 `PUT /api/v1/admin/platforms/{platformId}/mainland-china-status` 更新核验状态。字段用于声明管理员已核对服务范围和计价；每条方案仍需独立核对官方入口。

## 验收

- 同一 GPU 型号和卡数的国内公开报价保留官方来源和实际核验时间；费用未知时保留「待确认」。
- 用真实平台核对公开列表、详情和经核验的官方入口 302。
- 按 ADR 0025 保留两家比价和至少一家实际自动采集、管理员回查及提前核验 CSV 的证据。真实端到端验收仍在暂停中的 9-6 进行。
