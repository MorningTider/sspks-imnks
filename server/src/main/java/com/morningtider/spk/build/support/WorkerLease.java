package com.morningtider.spk.build.support;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 将远程 Worker 的租约与认证账号一同保存，HTTP 接口仍传递原有 UUID。
 */
public final class WorkerLease {

    public static final String LOCAL_ACCOUNT = "spk-worker";

    private static final Pattern TOKEN = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");

    private WorkerLease() {}

    /**
     * 生成待写入队列的租约。
     *
     * @param worker 已认证的节点账号或本机账号
     * @return 内部租约标识
     */
    public static String issue(String worker) {
        return scope(worker, UUID.randomUUID().toString());
    }

    /**
     * 将客户端提交的 UUID 绑定到已认证节点。
     *
     * @param worker 已认证的节点账号
     * @param token HTTP 接口提交的 UUID
     * @return 用于校验队列状态的内部租约标识
     */
    public static String scope(String worker, String token) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            throw new BuildException(BuildErrorCode.BUILD_LEASE_LOST);
        }
        return LOCAL_ACCOUNT.equals(worker) ? token : worker + "~" + token;
    }

    /**
     * 从内部租约取出公开给领取节点的 UUID。
     *
     * @param lease 服务端保存的内部租约
     * @return HTTP Worker 协议使用的 UUID
     */
    public static String token(String lease) {
        return lease.substring(lease.indexOf('~') + 1);
    }
}
