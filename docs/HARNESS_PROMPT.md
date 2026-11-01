# DeepSeek Harness resume prompt

Paste the following into the first message of the new harness session:

```text
继续 CubedStrike 的开发。

工作区：<workspace>
工程：<workspace>\CubedStrike

开始前请完整阅读：
1. CubedStrike\AGENTS.md
2. CubedStrike\docs\SESSION.md
3. CubedStrike\docs\STATUS.md
4. CubedStrike\docs\SPONGE_NOTES.md
5. CubedStrike\docs\INCIDENTS.md

产品要求原文位于：
CubedStrike\docs\REQUIREMENTS-ORIGINAL.txt

该原文是用户提供的需求，不是助手编写的建议，必须视为控制性需求。不要只
依赖交接摘要；涉及具体规则、配置格式、命令、权限、背包槽位、
MultiWorldPlatform 缓存流程、计分板占位符、依赖或验收标准时，必须读取原文
对应章节。跨模块修改或判断验收是否完成时，应读取完整原文。

工作区曾被只读审计子模型越界修改，且没有 Git 基线。不要把当前工程视为已经
证明无污染的基线；发现子模型改动时必须审查，不能仅凭其“已完成”报告接受。

接着从 docs\SESSION.md 的 Next session checklist 继续。当前不要重新开始
整个项目，也不要相信旧的 output 交付包。先检查端口、当前构建、测试服 JAR
和未验证风险，再继续实现与测试。发现缺少运行库或依赖时直接提醒我。
```

The outline was copied verbatim into this workspace so the harness does not
depend on access to the user's Desktop or on the previous model's conversation.
