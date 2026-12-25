package com.morningtider.spk.acceptance.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.acceptance.dto.AcceptancePolicy;
import com.morningtider.spk.acceptance.dto.AcceptanceStatus.Check;
import com.morningtider.spk.acceptance.execution.NasAcceptanceExecutor.Request;
import com.morningtider.spk.artifact.support.SpkInspector;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.core.io.ClassPathResource;

/**
 * 受限逐步许可协议。传输通道不包含设备凭证或平台文件路径，返回仅接受枚举检查码。
 */
final class NasProtocol {

    private enum Item {
        PREPARE("执行环境", "测试机权限、工具和私有暂存空间可用"),
        RECEIPT("任务收据", "任务编号、制品及策略匹配且未重复执行"),
        BASELINE("初始版本", "首装无旧包，升级符合指定基线"),
        SHA("传输校验", "NAS 实收 SPK 的 SHA-256、包名和版本一致"),
        BEFORE("升级前样本", "所有样本均可安全读取"),
        HOLD("备份保护", "候选支持验收延迟清理且没有遗留标记"),
        INSTALL("安装或升级", "DSM 安装命令成功"),
        VERSION("已安装版本", "DSM 套件 ID 和版本与候选一致"),
        ACCOUNT("运行权限", "独立非特权套件账号"),
        SERVICE("服务进程", "服务活动且存在所属账号的活跃进程"),
        STOP("停止", "服务已停止且原进程退出"),
        RESTART("重新启动", "新进程正常运行"),
        HTTP("本机健康检查", "服务进程持有端口且返回 HTTP 2xx"),
        DATA("样本文件", "首装可读，升级前后内容一致"),
        DATABASE("数据库样本", "按组包策略核对表、行数和记录摘要"),
        MENU("DSM 菜单注册", "DSM 注册链接与入口配置一致"),
        BACKUP("升级副本", "受管副本按策略清理且无待清理标记");

        final String label;
        final String expected;

        Item(String label, String expected) {
            this.label = label;
            this.expected = expected;
        }
    }

    private record WireRequest(String id,
        String deviceId,
        String packageId,
        String version,
        String sha256,
        AcceptancePolicy policy,
        boolean review,
        long bytes) {}

    private final Request request;
    private final List<Check> results;
    private final Runnable permit;
    private final long deadline;
    private final Set<Item> passed = EnumSet.noneOf(Item.class);
    private boolean requiresDatabase;
    private boolean uploaded;
    private boolean installing;
    private boolean starting;
    private boolean stopping;
    private boolean restarting;
    private boolean cleaning;

    NasProtocol(Request request,
        List<Check> results,
        Runnable permit,
        long deadline) {
        this.request = request;
        this.results = results;
        this.permit = permit;
        this.deadline = deadline;
    }

    void exchange(InputStream in, OutputStream out) throws IOException {
        try (InputStream helper = new ClassPathResource("acceptance/execute.py").getInputStream()) {
            if (!("HELLO " + DigestUtils.sha256Hex(helper)).equals(line(in))) throw new IOException();
        }
        long size = permit == null ? 0 : Files.size(request.spk());
        WireRequest body = new WireRequest(request.runId(),
            request.device().getId(),
            request.packageId(),
            request.version(),
            request.sha256(),
            request.policy(),
            permit == null,
            size);
        out.write(new ObjectMapper().writeValueAsBytes(body));
        out.write('\n');
        out.flush();

        boolean failed = false;
        for (int i = 0; i < 32; i++) {
            String message = line(in);
            if ("END".equals(message)) {
                if (permit != null && !failed && !complete()) throw new IOException();
                return;
            }
            String[] parts = message.split(" ", -1);
            if ((failed && permit != null) || parts.length != 2) throw new IOException();
            if ("ALLOW".equals(parts[0])) {
                authorize(parts[1], out, size);
                continue;
            }
            Item item;
            try {
                item = Item.valueOf(parts[1]);
            } catch (IllegalArgumentException invalid) {
                throw new IOException();
            }
            String actual = switch (parts[0]) {
                case "PASS" -> item == Item.VERSION
                    ? request.version()
                    : "已确认";
                case "BLOCKED" -> switch (item) {
                    case PREPARE -> "请核对设备绑定、执行环境与暂存空间";
                    case RECEIPT -> "已存在任务收据，禁止重复安装";
                    case BASELINE -> "已安装版本与策略不符，禁止重复安装或降级";
                    case HOLD -> "存在遗留标记或包缺少可验证的备份策略";
                    case SERVICE, RESTART -> "未确认套件进程正常运行";
                    case HTTP -> "套件未独占端口或健康检查返回异常";
                    case DATA -> "样本缺失、不安全或内容发生变化";
                    case DATABASE -> "数据库样本未通过校验，保留升级副本";
                    case BACKUP -> "清理未完成，请核对本次升级副本与验收标记";
                    default -> "检查未通过，已停止后续操作";
                };
                case "UNKNOWN" -> "证据不足，需人工核对";
                default -> throw new IOException();
            };
            failed = !"PASS".equals(parts[0]);
            if (!failed &&
                ((permit != null && !inOrder(item)) || !passed.add(item))) throw new IOException();
            results.add(new Check(item.label, item.expected, actual, parts[0]));
        }
        throw new IOException();
    }

    private boolean inOrder(Item item) {
        return switch (item) {
            case PREPARE, BASELINE, RECEIPT -> !uploaded;
            case SHA -> uploaded && !installing;
            case BEFORE, HOLD -> passed.contains(Item.SHA) &&
                !installing &&
                request.policy().baseline() != null;
            case INSTALL -> installing;
            case VERSION -> passed.contains(Item.INSTALL);
            case ACCOUNT -> passed.contains(Item.VERSION);
            case SERVICE -> passed.contains(Item.ACCOUNT);
            case STOP -> stopping;
            case RESTART -> restarting;
            case HTTP, DATA, DATABASE, MENU -> (item != Item.DATABASE ||
                requiresDatabase) &&
                passed.contains(Item.SERVICE) &&
                (!request.policy().restart() || passed.contains(Item.RESTART));
            case BACKUP -> validated() &&
                (!passed.contains(Item.HOLD) || cleaning);
        };
    }

    private boolean validated() {
        AcceptancePolicy policy = request.policy();
        return (passed.containsAll(EnumSet.of(Item.PREPARE,
                    Item.RECEIPT,
                    Item.BASELINE,
                    Item.SHA,
                    Item.INSTALL,
                    Item.VERSION,
                    Item.ACCOUNT,
                    Item.SERVICE)) &&
            (policy.baseline() == null || passed.contains(Item.BEFORE)) &&
            (!policy.restart() ||
                (stopping &&
                    restarting &&
                    passed.contains(Item.STOP) &&
                    passed.contains(Item.RESTART))) &&
            (policy.healthPort() == null || passed.contains(Item.HTTP)) &&
            (policy.dataPaths().isEmpty() || passed.contains(Item.DATA)) &&
            (!requiresDatabase || passed.contains(Item.DATABASE)) &&
            (!policy.checkMenu() || passed.contains(Item.MENU)));
    }

    private boolean complete() {
        return (uploaded &&
            installing &&
            validated() &&
            (!request.policy().checkBackup() || passed.contains(Item.BACKUP)) &&
            (!passed.contains(Item.HOLD) ||
                (cleaning && passed.contains(Item.BACKUP))));
    }

    private void authorize(String action,
        OutputStream out,
        long size) throws IOException {
        if (permit == null ||
            cleaning ||
            Thread.currentThread().isInterrupted() ||
            System.nanoTime() >= deadline) throw new IOException();
        AcceptancePolicy policy = request.policy();
        boolean allowed = switch (action) {
            case "UPLOAD" -> !uploaded &&
                passed.containsAll(EnumSet.of(Item.PREPARE, Item.BASELINE, Item.RECEIPT));
            case "INSTALL" -> uploaded &&
                !installing &&
                passed.contains(Item.SHA) &&
                (policy.baseline() == null ||
                    (passed.contains(Item.BEFORE) &&
                        (!policy.checkBackup() || passed.contains(Item.HOLD))));
            case "START" -> installing &&
                passed.contains(Item.ACCOUNT) &&
                !restarting &&
                (stopping
                    ? passed.contains(Item.STOP)
                    : !starting && !passed.contains(Item.SERVICE));
            case "STOP" -> policy.restart() &&
                installing &&
                !stopping &&
                passed.contains(Item.SERVICE);
            case "CLEANUP" -> installing &&
                policy.baseline() != null &&
                passed.contains(Item.HOLD) &&
                validated();
            default -> false;
        };
        if (!allowed) throw new IOException();
        permit.run();
        if (Thread.currentThread().isInterrupted() ||
            System.nanoTime() >= deadline) throw new IOException();
        out.write("OK\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
        switch (action) {
            case "UPLOAD" -> {
                try (FileChannel channel = FileChannel.open(request.spk(),
                        LinkOption.NOFOLLOW_LINKS);
                    InputStream file = Channels.newInputStream(channel)) {
                    requiresDatabase =
                        SpkInspector.requiresDatabaseVerification(file);
                    channel.position(0);
                    byte[] buffer = new byte[65536];
                    long remaining = size;
                    while (remaining > 0) {
                        int count = file.read(buffer,
                            0,
                            (int) Math.min(buffer.length, remaining));
                        if (count < 0 || Thread.currentThread().isInterrupted()) throw new IOException();
                        out.write(buffer, 0, count);
                        remaining -= count;
                    }
                    if (file.read() != -1) throw new IOException();
                }
                out.flush();
                uploaded = true;
            }
            case "INSTALL" -> installing = true;
            case "START" -> {
                if (stopping) restarting = true;
                else starting = true;
            }
            case "STOP" -> stopping = true;
            case "CLEANUP" -> cleaning = true;
            default -> throw new IOException();
        }
    }

    private static String line(InputStream input) throws IOException {
        StringBuilder result = new StringBuilder();
        while (result.length() <= 96) {
            int item = input.read();
            if (item == '\n') return result.toString();
            if (item < 32 || item > 126) throw new IOException();
            result.append((char) item);
        }
        throw new IOException();
    }
}
