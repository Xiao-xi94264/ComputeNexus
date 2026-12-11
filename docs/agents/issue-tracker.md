# Issue tracker

本仓库使用本地 Markdown 任务管理，不使用 GitHub Issues，也不依赖 `gh`。

## 目录约定

- 功能规格：`.scratch/<feature>/spec.md`，一个功能一份。
- 任务票：`.scratch/<feature>/issues/<NN>-<slug>.md`，从 `01` 开始编号，一票一文件。
- 文件名用英文短横线 slug，中文标题写在该文件第一行 `# ` 之后。

## 票的格式

票头固定三个字段：

```
Type: task
Status: needs-triage
Blocked by: 04
```

- `Status:` 记录当前状态，取值见 `docs/agents/triage-labels.md`。
- `Blocked by:` 写依赖的票号；无依赖写 `none`。
- 正文按需包含：`## 目标`、`## 范围`、`## 验收标准`。
- 讨论与分歧追加在 `## Comments`，不要改写已有条目。
- 完成后追加 `## Answer`（实现提交哈希、部署步骤）与 `## TDD 证据`（红灯到绿灯的过程）。

## 状态流转

新票先落 `needs-triage`，信息齐了转 `ready-for-agent`；开工后保持原状态直至实现与审查完成，再改为 `resolved`。
