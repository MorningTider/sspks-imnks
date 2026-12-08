package com.morningtider.spk.upstream.component;

import com.morningtider.spk.build.dto.BuildScriptValuesDto.Port;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.ValueType;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 工作台与图编译器共享的内置节点端口声明。
 */
public final class UpstreamWorkflowPorts {

    private UpstreamWorkflowPorts() {}

    /**
     * 由内置执行器提供的端口。
     */
    public record Contract(Kind kind, List<Port> inputs, List<Port> outputs) {}

    /**
     * 列出内置节点声明，供工作台读取。
     *
     * @return 有固定端口的节点
     */
    public static List<Contract> catalog() {
        return Arrays.stream(Kind.values())
            .map(UpstreamWorkflowPorts::contract)
            .filter(contract ->
                    !contract.inputs().isEmpty() ||
                    !contract.outputs().isEmpty())
            .toList();
    }

    /**
     * 读取节点类型的内置端口。
     *
     * @param kind 节点类型
     * @return 契约及输入输出
     */
    public static Contract contract(Kind kind) {
        return switch (kind) {
            case DETECT -> new Contract(kind,
                List.of(),
                List.of(new Port("repository", ValueType.STRING),
                    new Port("ref", ValueType.STRING),
                    new Port("commit", ValueType.STRING),
                    new Port("release", ValueType.RELEASE)));
            case RESOLVE_RELEASE -> new Contract(kind,
                List.of(new Port("repository", ValueType.STRING),
                    new Port("tag", ValueType.STRING)),
                List.of(new Port("release", ValueType.RELEASE)));
            case RELEASE_ARCHIVE -> archive(kind,
                List.of(new Port("release", ValueType.RELEASE),
                    new Port("name", ValueType.STRING)));
            case FETCH_ARCHIVE -> archive(kind,
                List.of(new Port("url", ValueType.STRING),
                    new Port("sha256", ValueType.STRING)));
            case FETCH_SPK -> spkSource(kind,
                List.of(new Port("url", ValueType.STRING),
                    new Port("sha256", ValueType.STRING)));
            case DISCOVER_SPK -> new Contract(kind,
                List.of(new Port("url", ValueType.STRING),
                    new Port("suffix", ValueType.STRING)),
                List.of(new Port("url", ValueType.STRING)));
            case CATALOG_SPK -> spkSource(kind,
                List.of(new Port("sourceId", ValueType.STRING),
                    new Port("sourceUrl", ValueType.STRING),
                    new Port("packageId", ValueType.STRING),
                    new Port("unique", ValueType.STRING),
                    new Port("arch", ValueType.STRING),
                    new Port("firmware", ValueType.STRING)));
            case USE_SPK -> spkSource(kind, List.of());
            case READ_SOURCE_VALUE -> new Contract(kind,
                sourceInputs(new Port("format", ValueType.STRING),
                    new Port("selector", ValueType.STRING)),
                List.of(new Port("text", ValueType.STRING)));
            case PREPARE_NPM -> archive(kind, sourceInputs());
            case PREPARE_UV -> archive(kind,
                sourceInputs(new Port("platform", ValueType.STRING),
                    new Port("python", ValueType.STRING),
                    new Port("sourceMode", ValueType.STRING)));
            case PREPARE_SOURCE -> new Contract(kind,
                List.of(new Port("repository", ValueType.STRING),
                    new Port("commit", ValueType.STRING)),
                List.of(new Port("archive", ValueType.SOURCE_ARCHIVE)));
            case HTTP, NOTIFY -> new Contract(kind,
                List.of(),
                List.of(new Port("status", ValueType.NUMBER),
                    new Port("body", ValueType.JSON)));
            case GATE -> new Contract(kind,
                List.of(),
                List.of(new Port("approved", ValueType.BOOLEAN),
                    new Port("note", ValueType.STRING)));
            case CALL -> new Contract(kind,
                List.of(),
                List.of(new Port("result", ValueType.JSON)));
            case FOR_EACH, REPEAT -> new Contract(kind,
                List.of(),
                List.of(new Port("results", ValueType.JSON)));
            case BUILD_APPLICATION -> archive(kind, List.of());
            case PACKAGE_SPK -> new Contract(kind,
                List.of(new Port("application", ValueType.ARCHIVE)),
                List.of(new Port("artifactId", ValueType.STRING)));
            case
                BUILD_SPK,
                IMPORT_SPK,
                VERIFY_SPK,
                CHECK_PACKAGE,
                APPROVAL,
                PUBLISH -> new Contract(kind,
                List.of(),
                List.of(new Port("artifactId", ValueType.STRING)));
            default -> new Contract(kind, List.of(), List.of());
        };
    }

    /**
     * 读取包含脚本声明的实际产出端口。
     *
     * @param step 已配置的节点
     * @return 节点能提供的输出
     */
    public static List<Port> outputs(Step step) {
        return step.kind() == Kind.SCRIPT && step.values() != null
            ? step.values().outputs()
            : contract(step.kind()).outputs();
    }

    private static List<Port> sourceInputs(Port... fields) {
        List<Port> inputs = new ArrayList<>(List.of(new Port("repository", ValueType.STRING),
                new Port("commit", ValueType.STRING),
                new Port("path", ValueType.STRING)));
        inputs.addAll(List.of(fields));
        return List.copyOf(inputs);
    }

    private static Contract archive(Kind kind, List<Port> inputs) {
        return new Contract(kind,
            inputs,
            List.of(new Port("archive", ValueType.ARCHIVE)));
    }

    private static Contract spkSource(Kind kind, List<Port> inputs) {
        return new Contract(kind,
            inputs,
            List.of(new Port("artifactId", ValueType.STRING),
                new Port("packageId", ValueType.STRING),
                new Port("version", ValueType.STRING),
                new Port("sha256", ValueType.STRING)));
    }
}
