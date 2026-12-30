package com.morningtider.spk.platform.service;

import com.morningtider.spk.platform.dto.NetworkCatalog;

/**
 * 维护平台与 Worker 共用的网络授权清单。
 */
public interface NetworkCatalogService {
    /**
     * 获取当前持久化修订。
     *
     * @return 已保存的网络清单，尚未接管时为空
     */
    NetworkCatalog current();

    /**
     * 读取租约所需的网络清单摘要。
     *
     * @return 对应 Worker 文件的 SHA-256 十六进制值，尚未接管时为空
     */
    String digest();

    /**
     * 获取管理端表单，尚未接管时回填原部署值。
     *
     * @return 当前网络清单及可编辑状态
     */
    NetworkCatalog read();

    /**
     * 按原修订提交授权并发布同内容的 Worker 副本。
     *
     * @param input 管理员核对过的网络清单
     * @param actor 管理员用户名
     * @return 已保存的新修订
     */
    NetworkCatalog save(NetworkCatalog input, String actor);
}
