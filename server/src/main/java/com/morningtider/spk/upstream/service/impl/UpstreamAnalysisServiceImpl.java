package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisReportDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.entity.UpstreamAnalysisReportDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamAnalysisReportMapper;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamAnalysisService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.StringReader;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * 按已检测的提交生成静态分析报告。
 */
@Service
@Slf4j
public class UpstreamAnalysisServiceImpl implements UpstreamAnalysisService {

    private static final Pattern PYTHON_REQUIREMENT = Pattern.compile("^([a-zA-Z0-9][a-zA-Z0-9._-]{0,127})(?=\\s*(?:\\[|[<>=!~;@#]|$))");
    private static final int MAX_BUILD_LOCATIONS = 24;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private GitCredentialService gitCredentials;

    @Resource
    private HttpsGitVersionLookup git;

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private UpstreamAnalysisReportMapper reports;

    @Override
    public UpstreamAnalysisDto analyze(String projectId, String commitSha) {
        UpstreamCheckDto observed = currentCandidate(projectId, commitSha);
        long attemptedAt = Instant.now().toEpochMilli();
        UpstreamAnalysisDto result;
        try {
            result = inspect(projectId, observed);
        } catch (UpstreamException failure) {
            if (!UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED.getCode().equals(failure.getErrorCode())) {
                log.warn("上游分析失败，项目 {}，提交 {}，错误码 {}",
                    projectId,
                    commitSha,
                    failure.getErrorCode());
                try {
                    reports.save(new UpstreamAnalysisReportDo(projectId,
                            observed.repository(),
                            commitSha,
                            observed.credentialId(),
                            null,
                            null,
                            attemptedAt,
                            failure.getErrorCode(),
                            failure.getMessage()));
                } catch (DataAccessException storage) {
                    failure.addSuppressed(storage);
                    log.warn("仓库分析失败摘要未写入，项目 {}", projectId);
                }
            }
            throw failure;
        }
        try {
            reports.save(new UpstreamAnalysisReportDo(projectId,
                    observed.repository(),
                    commitSha,
                    observed.credentialId(),
                    objectMapper.writeValueAsString(result),
                    Instant.now().toString(),
                    attemptedAt,
                    null,
                    null));
        } catch (JsonProcessingException | DataAccessException storage) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ANALYSIS_STORAGE,
                storage);
        }
        return result;
    }

    @Override
    public UpstreamAnalysisReportDto latest(String projectId,
        String commitSha) {
        UpstreamCheckDto observed = currentCandidate(projectId, commitSha);
        try {
            UpstreamAnalysisReportDo report = reports.find(projectId);
            if (report == null ||
                !commitSha.equals(report.commitSha()) ||
                !observed.repository().equals(report.repository()) ||
                !Objects.equals(observed.credentialId(), report.credentialId())) {
                return null;
            }
            UpstreamAnalysisDto details =
                report.reportJson() == null
                    ? null
                    : objectMapper.readValue(report.reportJson(),
                          UpstreamAnalysisDto.class);
            return new UpstreamAnalysisReportDto(details,
                report.analyzedAt(),
                report.attemptedAt(),
                report.errorCode(),
                report.errorMessage());
        } catch (JsonProcessingException | DataAccessException storage) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ANALYSIS_STORAGE,
                storage);
        }
    }

    private UpstreamCheckDto currentCandidate(String projectId,
        String commitSha) {
        UpstreamCheckDto observed = projects.latestCheck(projectId);
        if (observed == null ||
            commitSha == null ||
            !commitSha.equals(observed.candidate().commitSha())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
        return observed;
    }

    private UpstreamAnalysisDto inspect(String projectId,
        UpstreamCheckDto observed) {
        String commitSha = observed.candidate().commitSha();
        HttpsGitVersionLookup.BuildFiles files = git.buildFiles(observed.repository(),
            commitSha,
            observed.credentialId() == null
                ? null
                : gitCredentials.resolve(observed.credentialId(),
                      observed.repository()));
        UpstreamCheckDto current = projects.latestCheck(projectId);
        if (current == null ||
            !observed.candidate().equals(current.candidate()) ||
            !observed.repository().equals(current.repository()) ||
            !Objects.equals(observed.credentialId(), current.credentialId())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
        List<String> evidence = files.names();
        List<String> templates = templates(evidence);
        List<UpstreamAnalysisDto.BuildLocation> buildLocations = buildLocations(files);
        List<String> containerBuildFiles = evidence
            .stream()
            .filter(HttpsGitVersionLookup.CONTAINER_BUILD_FILES::contains)
            .toList();
        List<String> composeFiles = evidence
            .stream()
            .filter(HttpsGitVersionLookup.COMPOSE_FILES::contains)
            .toList();
        List<String> unknowns = new ArrayList<>();
        if (buildLocations.isEmpty()) {
            unknowns.add("未识别到可直接匹配的构建模板，请核对项目工作目录和打包方式。");
        }
        if (files.nestedScanTruncated() ||
            buildLocations.size() > MAX_BUILD_LOCATIONS) {
            unknowns.add("仓库文件或可用构建目录达到分析上限，请人工核对其余目录。");
        }
        if (evidence.contains("package.json") &&
            !templates.contains("npm") &&
            !templates.contains("pnpm")) {
            unknowns.add("未找到 npm 或 pnpm 锁文件，请确认包管理器和离线依赖。");
        }
        if (!composeFiles.isEmpty()) {
            unknowns.add("若选择容器部署，请核对 Container Manager 依赖、固定镜像及持久卷。");
        }
        unknowns.add("人工确认固定构建镜像、构建命令和产物路径。");
        unknowns.add("人工确认 DSM 运行时、启停入口、持久化目录和再分发权限。");
        return new UpstreamAnalysisDto(commitSha,
            evidence,
            templates,
            buildLocations.stream().limit(MAX_BUILD_LOCATIONS).toList(),
            !containerBuildFiles.isEmpty() || !composeFiles.isEmpty(),
            containerBuildFiles,
            composeFiles,
            evidence.contains(".spk/build.sh"),
            nodeDependencies(files.manifests().get("package.json")),
            mavenDependencies(files.manifests().get("pom.xml")),
            pythonDependencies(files.manifests().get("requirements.txt"),
                files.manifests().get("pyproject.toml")),
            unknowns);
    }

    private List<UpstreamAnalysisDto.BuildLocation> buildLocations(HttpsGitVersionLookup.BuildFiles files) {
        Map<String, List<String>> byDirectory = new LinkedHashMap<>();
        byDirectory.put(".", files.names());
        for (String name : files.nestedNames()) {
            int separator = name.lastIndexOf('/');
            byDirectory
                .computeIfAbsent(name.substring(0, separator), ignored ->
                    new ArrayList<>())
                .add(name.substring(separator + 1));
        }
        List<UpstreamAnalysisDto.BuildLocation> locations = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : byDirectory.entrySet()) {
            List<String> candidates = templates(entry.getValue());
            if (!candidates.isEmpty()) {
                locations.add(new UpstreamAnalysisDto.BuildLocation(entry.getKey(),
                        candidates));
            }
            if (locations.size() > MAX_BUILD_LOCATIONS) {
                break;
            }
        }
        return locations;
    }

    private List<String> templates(List<String> files) {
        List<String> templates = new ArrayList<>();
        if (files.contains("pom.xml")) {
            templates.add("maven");
        }
        if (files.contains("package.json") &&
            files.contains("package-lock.json")) {
            templates.add("npm");
        }
        if (files.contains("package.json") && files.contains("pnpm-lock.yaml")) {
            templates.add("pnpm");
        }
        if (files.contains("pyproject.toml") || files.contains("setup.py")) {
            templates.add("python");
        }
        return templates;
    }

    private List<String> nodeDependencies(String manifest) {
        if (manifest == null) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(manifest);
            if (root == null) {
                return List.of();
            }
            TreeSet<String> dependencies = new TreeSet<>();
            for (String section : List.of("dependencies",
                "optionalDependencies",
                "peerDependencies")) {
                root.path(section)
                    .fieldNames()
                    .forEachRemaining(name -> {
                        if (name.matches("(?:@[a-z0-9._-]+/)?[a-z0-9][a-z0-9._-]{0,150}") &&
                            name.length() <= 160) {
                            dependencies.add(name);
                        }
                    });
            }
            return dependencies.stream().limit(64).toList();
        } catch (IOException exception) {
            return List.of();
        }
    }

    private List<String> mavenDependencies(String manifest) {
        if (manifest == null) {
            return List.of();
        }
        TreeSet<String> dependencies = new TreeSet<>();
        try {
            DocumentBuilderFactory factory =
                DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",
                true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            DocumentBuilder parser = factory.newDocumentBuilder();
            parser.setErrorHandler(new DefaultHandler());
            Element project = parser
                .parse(new InputSource(new StringReader(manifest)))
                .getDocumentElement();
            if (!"project".equals(project.getLocalName())) {
                return List.of();
            }
            NodeList items = project.getElementsByTagNameNS("*", "dependency");
            for (int i = 0; i < items.getLength(); i++) {
                Element dependency = (Element) items.item(i);
                if (!"dependencies".equals(dependency.getParentNode().getLocalName()) ||
                    dependency.getParentNode().getParentNode() != project) {
                    continue;
                }
                String group = directText(dependency, "groupId");
                String artifact = directText(dependency, "artifactId");
                if (group.matches("[a-zA-Z0-9_.-]{1,120}") &&
                    artifact.matches("[a-zA-Z0-9_.-]{1,120}")) {
                    dependencies.add(group + ":" + artifact);
                }
            }
        } catch (IOException
            | SAXException
            | ParserConfigurationException exception) {
            return List.of();
        }
        return dependencies.stream().limit(64).toList();
    }

    private String directText(Element element, String name) {
        for (Node child = element.getFirstChild();
            child != null;
            child = child.getNextSibling()) {
            if (name.equals(child.getLocalName())) {
                return child.getTextContent().strip();
            }
        }
        return "";
    }

    private List<String> pythonDependencies(String requirements,
        String pyproject) {
        Stream<String> entries =
            requirements == null ? Stream.empty() : requirements.lines();
        if (pyproject != null) {
            TomlParseResult parsed = Toml.parse(pyproject);
            if (!parsed.hasErrors()) {
                entries = Stream.concat(entries,
                    dependencyEntries(parsed.get("project.dependencies")));
                if (parsed.get("project.optional-dependencies") instanceof
                        TomlTable optional) {
                    entries = Stream.concat(entries,
                        optional
                            .keySet()
                            .stream()
                            .flatMap(key ->
                                dependencyEntries(optional.get(List.of(key)))));
                }
                if (parsed.get("tool.poetry.dependencies") instanceof
                        TomlTable poetry) {
                    entries = Stream.concat(entries,
                        poetry
                            .keySet()
                            .stream()
                            .filter(name -> !"python".equalsIgnoreCase(name)));
                }
            }
        }
        return entries
            .map(String::strip)
            .map(PYTHON_REQUIREMENT::matcher)
            .filter(matcher -> matcher.find())
            .map(matcher -> matcher.group(1))
            .distinct()
            .sorted()
            .limit(64)
            .toList();
    }

    private Stream<String> dependencyEntries(Object value) {
        if (value instanceof TomlArray array) {
            return array
                .toList()
                .stream()
                .filter(String.class::isInstance)
                .map(String.class::cast);
        }
        return Stream.empty();
    }
}
