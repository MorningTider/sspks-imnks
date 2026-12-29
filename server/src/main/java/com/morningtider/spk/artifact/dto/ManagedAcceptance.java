package com.morningtider.spk.artifact.dto;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;

/**
 * 租约固定的执行参数。只传相对本机受信声明的可编辑差异，不能传送或替换执行代码。
 */
public record ManagedAcceptance(String extensionsSha256,
    String contractsSha256,
    List<Rule> rules) {
    /**
     * 一个套件当前已批准的参数差异。
     */
    public record Rule(String packageId, long revision, ObjectNode values) {}
}
