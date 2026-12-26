package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.OnboardingMatch;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowNodeTemplateDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowNodeTemplateDto.Contract;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowNodeTemplateDto.Onboarding;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 从固定提交的普通文件清单匹配管理员启用的独立应用构建节点。
 */
final class OnboardingRules {

    private OnboardingRules() {}

    static Optional<OnboardingMatch> match(Set<String> regularPaths,
        UpstreamWorkflowNodeTemplateDto template) {
        Contract contract = template.contract();
        if (contract == null || contract.onboarding() == null) return Optional.empty();
        BuildScriptDto script = workerScript(template.script(), contract);
        String prefix = ".".equals(script.workDirectory())
            ? ""
            : script.workDirectory() + "/";
        Onboarding rule = contract.onboarding();
        if (!rule
                .matchFiles()
                .stream()
                .allMatch(file -> regularPaths.contains(prefix + file))) {
            return Optional.empty();
        }
        return Optional.of(new OnboardingMatch(template.id(), template.name(), script, rule));
    }

    static BuildScriptDto workerScript(BuildScriptDto script,
        Contract contract) {
        Onboarding rule = contract.onboarding();
        if (!contract.inputs().isEmpty() ||
            !contract.outputs().isEmpty() ||
            !contract.defaults().isEmpty() ||
            !contract.fileInputs().isEmpty() ||
            contract.fileOutput() ||
            (!".".equals(script.workDirectory()) &&
                !validPath(script.workDirectory())) ||
            !validFiles(rule.matchFiles()) ||
            !validApplication(rule)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ONBOARDING_INVALID);
        }
        script.validate();
        if (script.command().indexOf('\r') >= 0) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ONBOARDING_INVALID);
        }
        BuildScriptDto worker = script.forWorker();
        if (worker != script) worker.validate();
        return worker;
    }

    private static boolean validFiles(List<String> files) {
        return (files != null &&
            !files.isEmpty() &&
            files.size() <= 4 &&
            new HashSet<>(files).size() == files.size() &&
            files.stream().allMatch(OnboardingRules::validPath));
    }

    private static boolean validApplication(Onboarding rule) {
        return (("x86_64".equals(rule.architecture()) ||
                "armv8".equals(rule.architecture())) &&
            validPath(rule.artifactPath()) &&
            validCommand(rule.startCommand()) &&
            !rule.startCommand().strip().matches("exec(?: +exec)*") &&
            (rule.readyCommand() == null ||
                validCommand(rule.readyCommand())) &&
            rule.dataDirectory().length() <= 240 &&
            rule
                .dataDirectory()
                .matches("[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)*") &&
            (rule.port() == null ||
                (rule.port() >= 1 && rule.port() <= 65535)) &&
            (rule.dependencyArchiveSha256() == null ||
                rule.dependencyArchiveSha256().matches("[a-f0-9]{64}")));
    }

    private static boolean validPath(String path) {
        return (path != null &&
            path.matches("[A-Za-z0-9_.@/+ -]{1,512}") &&
            Arrays.stream(path.split("/", -1)).noneMatch(part ->
                    part.isBlank() ||
                    !part.equals(part.strip()) ||
                    ".".equals(part) ||
                    "..".equals(part) ||
                    ".git".equalsIgnoreCase(part)));
    }

    private static boolean validCommand(String command) {
        return (command != null &&
            !command.isBlank() &&
            command.length() <= 2048 &&
            command.chars().noneMatch(Character::isISOControl));
    }
}
