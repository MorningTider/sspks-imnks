package com.morningtider.spk.upstream.dto;

/**
 * 仅供服务端 Git 请求使用的短期认证信息。
 */
public record GitRepositoryAccessDto(String username, String secret) {
    /**
     * 返回不含认证信息的调试描述。
     *
     * @return 类型名称
     */
    @Override
    public String toString() {
        return "GitRepositoryAccessDto";
    }
}
