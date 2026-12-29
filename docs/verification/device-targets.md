# 按设备校验、预览和回退套件源

## 选择机型

- 在流水线的「校验套件」节点选择已同步的群晖机型，或填写完整的 `unique`。选择清单会填入机型、芯片和 DSM 版本。保存后这些值属于当前修订，设备升级不会改写历史修订。仅按架构校验时不能证明指定机型满足套件的机型限制。
- 在网页套件目录按机型筛选已发布版本。公开查询示例为 `GET /api/public/packages/compatible?unique=synology_r1000_923%2B&firmware=7.2-72806`。URL 中的加号应写为 `%2B`。实际 DSM 套件中心仍按请求携带的机型、架构、固件和通道筛选。
- 在第三方套件源的「DSM 目标矩阵」或聚合预览中可手填或从清单选择。选择机型只填表，执行查询时第三方目录会看到相应机型和固件。打开聚合预览默认按旧版目标读取目录。
- 管理端 `GET /api/admin/platform/settings/target` 的 `profiles` 按机型、芯片、固件去重，只建议已启用、最近五分钟内同步成功且有效的清单。没有有效清单时列表为空。顶层 `firmware` 是平台配置值。公开健康检查不返回设备清单。

## 回退前核对影响

在历史版本详情的「设备验收与供源回退」选择目标设备并刷新供源状态。核对当前供源、目标制品摘要、拟下架清单和其他设备的供源变化后，再确认全局回退。

**选中的设备决定哪些高版本符合下架条件，下架在平台正式源全局生效。** 例如同一制品同时支持多台 NAS，下架后这些设备都可能受影响。影响表只列出有清单且供源会变化的已知设备。未登记的设备也可能受影响。回退会暂停该套件的自动发布、使相关验收地址失效，并保留 NAS 上已安装的版本。第三方源不在模拟范围内。

```mermaid
sequenceDiagram
    participant U as 管理员
    participant S as DeviceSupplyService
    participant R as DsmRepositoryService
    U->>S: 请求设备预览
    S->>S: 检查清单、制品和兼容性，模拟下架影响
    S-->>U: 当前版本、目标版本、受影响列表、确认摘要
    U->>S: 确认全局回退并提交摘要
    S->>S: 在事务内重读清单并重新计算
    alt 快照过期、摘要不同或回退条件改变
        S-->>U: 拒绝写入，要求重新预览
    else 计划仍然有效
        S->>R: 复核审批、当前版本及拟下架集合
        R->>R: 按原供源规则执行并记录变更
        R-->>U: 返回结果，刷新版本详情
    end
```

管理员预览使用 `GET /api/admin/devices/{id}/supply-preview/{artifactId}?deviceTarget=true`。仅在 `canRollback` 为真且返回 `confirmation` 时允许确认。提交到 `POST /api/admin/devices/{id}/supply-rollback/{artifactId}`，表单带 `confirmation`，请求头带 CSRF 令牌。摘要绑定目标快照、当前和目标制品、拟下架集合及已知影响，只用于检测变化。操作仍需要管理员权限和既有的发布审批。清单更新或计划变化后应重新核对影响。

旧版供源入口、没有 `deviceTarget` 的预览、历史无机型修订及旧版实机审批继续沿用原先的 DS920+ 规则。其他设备的验收记录不会替代旧版自动发布所需的证据。

## 针对指定机型核对下载证据

在有权读取测试源和访问日志的环境中，以同一组套件、摘要和设备参数执行两次核对。第一步读取目录和制品并保存证据，第二步离线比对日志。

```bash
probe=(python3 deploy/tools/verify-dsm-source.py "$SOURCE" "$PACKAGE" "$VERSION"
       --unique synology_r1000_923+ --arch r1000 --dsm-major 7
       --dsm-minor 2 --dsm-build 72806 --expected-sha256 "$SHA256")
"${probe[@]}" --save-reference "$REFERENCE"
"${probe[@]}" --reference "$REFERENCE" --access-log "$ACCESS_LOG" --since "$START_ISO8601"
```

升级测试在第二步额外传入 `--from-version`。日志中的机型、客户端标识、固件、安装方式、时间和完整下载字节数必须匹配。如果请求包含架构，也必须与指定目标一致。旧格式证据缺少机型、芯片和主版本，仅允许在原 DS920+、geminilake、DSM 7 组合下核对。

相关回归用例包括 `DeviceSupplyTest`、`ExternalCatalogServiceTest`、`web/tests/deviceRollback.test.mjs` 和 `deploy/tests/test_dsm_target_log.py`。设备清单来源见[设备 Agent](device-agent.md)，验收流程见[验收工作流](acceptance-workflow.md)。
