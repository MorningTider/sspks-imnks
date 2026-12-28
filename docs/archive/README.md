# 历史设计与验收记录

[回到当前文档](../README.md)

这里按原有主题保存项目演进过程。文中的完成度、版本、测试机型、菜单和上线结论只对应记录当时的环境。查当前行为时，请从[架构与代码入口](../development/architecture.md)定位实现。

## 平台演进

- [初期需求](requirements.md)与[原架构方案](architecture.md)
- [决策和待确认项](decisions-and-open-items.md)
- [阶段功能清单](feature-checklist.md)与[交付和实机验收台账](delivery-plan.md)

## 流水线演进

- [自动验收的历史样本](automatic-regression.md)
- [画布、节点及交互设计](spk-workflow/design.md)，含当时的原型图
- [实施记录](spk-workflow/implementation.md)与[重构计划](spk-workflow/refactoring-plan.md)
- [Worker 拆分方案](spk-workflow/worker-design.md)与[配置审查](spk-workflow/configuration-audit.md)

需要还原某次部署的操作步骤时，可用对应提交查看当时的文档，先确认该提交中的路径。例如，查看 1.0 标签的旧部署文档可以执行 `git show v1.0.0:docs/operations.md`。
