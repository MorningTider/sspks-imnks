package com.morningtider.spk.platform.service;

import com.morningtider.spk.platform.component.NetworkRoutes;
import com.morningtider.spk.platform.dto.DependencyCatalog;
import com.morningtider.spk.platform.dto.DependencyDirectoryDto;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.DependencyTimeout;
import com.morningtider.spk.platform.dto.ToolMetadata.Endpoint;
import java.net.Proxy;
import java.util.List;

/**
 * 管理自动构建的依赖下载源。
 */
public interface DependencySourcesService {
    /**
     * 读取当前下载策略修订，供短期检测结果校验使用。
     *
     * @return 策略修订
     */
    long policyRevision();

    /**
     * 限定样本探测为已启用来源中的单个出口，禁止自动切换。
     *
     * @param catalog 当前管理目录摘要
     * @param ecosystem 生态标识
     * @param route 需要核验的出口
     * @return Worker 所需的授权与目录引用
     */
    DependencySources probeSnapshot(String catalog,
        String ecosystem,
        DependencySources.Route route);

    /**
     * 获取本生态的连接检测和文件验证时间。
     *
     * @param ecosystem 生态标识
     * @return 生效值，无覆盖时为默认值
     */
    DependencyTimeout timeout(String ecosystem);

    /**
     * 仅修改当前生态的手动检测设置。
     *
     * @param ecosystem 生态标识
     * @param input 时限及原修订
     * @param actor 管理员
     * @return 更新后的修订及生效值
     */
    DependencyTimeout saveTimeout(String ecosystem,
        DependencyTimeout input,
        String actor);

    /**
     * 查询有序策略及部署允许的选项。
     *
     * @return 可选项和当前策略
     */
    DependencyDirectoryDto read();

    /**
     * 查询全部来源及管理能力。
     *
     * @return 含停用项的完整清单
     */
    DependencyCatalog catalog();

    /**
     * 校验来源及现有引用，再同步 Worker 副本。
     *
     * @param input 管理员提交的整份目录
     * @param actor 操作者
     * @return 生效的完整清单
     */
    DependencyCatalog saveCatalog(DependencyCatalog input, String actor);

    /**
     * 按当前目录解析明确授权的测试目标，允许手动检测停用项。
     *
     * @param catalog 授权摘要
     * @param ecosystem 生态标识
     * @param route 来源和代理标识
     * @return 目标仓库信息，不包含认证凭据
     */
    DependencySources.Repository verificationSource(String catalog,
        String ecosystem,
        DependencySources.Route route);

    /**
     * 保存随构建结果上报的汇总。缺失或格式不符时不计入统计。
     *
     * @param task 构建任务
     * @param attempt 单次尝试
     * @param summary Worker 领取阶段日志
     */
    void recordTransfers(String task, String attempt, String summary);

    /**
     * 使用当前授权目录检测单个下载出口，草稿不会被保存。
     *
     * @param catalog 页面读取的授权目录摘要
     * @param ecosystem 生态标识
     * @param route 来源和代理标识
     * @return 平台侧连接检测结果
     */
    NetworkRoutes.Check check(String catalog,
        String ecosystem,
        DependencySources.Route route);

    /**
     * 以页面读取的修订和授权目录为前提更新路由。
     *
     * @param policy 管理员选择的依赖源
     * @param actor 管理员名称
     * @return 更新后的设置
     */
    DependencyDirectoryDto save(DependencySources policy, String actor);

    /**
     * 冻结本次领取的来源。未设置覆盖时沿用官方源。
     *
     * @return 已配置的分组或空
     */
    DependencySources snapshot();

    /**
     * 检查生态是否有实际生效的 Worker 出口，包括平台改址后的默认源。
     *
     * @param ecosystem 依赖生态
     * @return 是否需要下发该生态的依赖源策略
     */
    public boolean hasWorkerGroup(String ecosystem);

    /**
     * 只返回当前模板已覆盖的元数据出口。未覆盖的服务使用官方地址与工具目录代理。
     * @param template 构建模板
     * @param route 工具目录出口名
     * @param proxy 工具目录实际代理
     * @return 同一次匹配冻结的出口列表
     */
    List<Endpoint> metadata(String template, String route, Proxy proxy);

    /**
     * 检查 Worker 是否认识已配置的依赖源。
     *
     * @param catalog Worker 授权目录摘要
     * @return 两端部署授权一致或未启用新策略
     */
    default boolean compatible(String catalog) {
        return compatible(catalog, false);
    }

    /**
     * 获取任务前同时检查部署指纹和读取私有目录的能力。
     *
     * @param catalog Worker 的部署目录指纹
     * @param managed 是否支持读取私有目录
     * @return 当前 Worker 能否执行有依赖源要求的任务
     */
    default boolean compatible(String catalog, boolean managed) {
        return compatible(catalog, managed, false);
    }

    /**
     * 按 Worker 支持的授权清单版本决定是否可领取。
     * @param catalog 部署指纹
     * @param managed 能否读取共享目录
     * @param v2 能否读取可替换预置项的完整清单
     * @return 是否兼容当前生效出口
     */
    boolean compatible(String catalog, boolean managed, boolean v2);

    /** 当前已保存目录是否要求第二版协议。 */
    boolean requiresCatalogV2();
}
