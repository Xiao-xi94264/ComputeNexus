# Triage labels

五个分诊标签只记录在本地 Markdown 票的 `Status:` 字段里，不创建 GitHub 标签。

| 标签 | 含义 |
| --- | --- |
| `needs-triage` | 新票默认状态，尚未判断是否可交付 |
| `needs-info` | 缺关键信息，等提出者补充 |
| `ready-for-agent` | 信息完整、边界清晰，可交给 Agent 实现 |
| `ready-for-human` | 需要人来判断或操作，Agent 不应自行推进 |
| `wontfix` | 已决定不做，保留记录 |

`resolved` 不属于分诊标签，是实现完成后的终态。
