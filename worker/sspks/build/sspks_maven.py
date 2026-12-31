"""Resolve a static subset of Maven's model from verified Central files only.

The caller supplies a restricted Central path reader. No Maven process, extension,
wrapper, settings file, repository declaration or build script runs on the host.
"""
from __future__ import annotations

from dataclasses import dataclass, field
import re
import xml.etree.ElementTree as ET
import zipfile

from sspks.runtime.sspks_core import DependencyArchiveError


def require(condition, reason):
    if not condition:
        raise DependencyArchiveError(reason + " Provide a verified dependency archive or checksum manifest.")


def xml(text):
    require("<!DOCTYPE" not in text.upper() and "<!ENTITY" not in text.upper(), "XML entities are not supported.")
    root = ET.fromstring(text)
    for element in root.iter():
        element.tag = element.tag.rsplit("}", 1)[-1]
    return root


def literal(value, properties):
    pattern = re.compile(r"\$\{([^}]+)}")
    for _ in range(12):
        if "${" not in value:
            return value.strip()
        require(len(value) <= 1024, "Oversized Maven expression.")
        replaced = pattern.sub(lambda match: properties.get(match[1], match[0])[:512], value)
        if replaced == value:
            break
        value = replaced
    return value.strip()


def coordinate(group, name, version):
    require(re.fullmatch(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,179}", group) and ".." not in group
            and not group.endswith(".") and re.fullmatch(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,179}", name)
            and re.fullmatch(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,119}", version)
            and not version.upper().endswith("SNAPSHOT") and version.upper() not in ("LATEST", "RELEASE"),
            "Maven coordinates must be fixed releases without dynamic expressions.")
    return group, name, version


def location(gav, kind, classifier=""):
    group, name, version = coordinate(*gav)
    require(not classifier or re.fullmatch("[A-Za-z0-9_.-]{1,96}", classifier), "Invalid classifier.")
    suffix = "-" + classifier if classifier else ""
    return f"{group.replace('.', '/')}/{name}/{version}/{name}-{version}{suffix}.{kind}"


@dataclass
class Model:
    properties: dict = field(default_factory=dict)
    versions: dict = field(default_factory=dict)
    dependencies: list = field(default_factory=list)
    plugin_versions: dict = field(default_factory=dict)
    plugins: list = field(default_factory=list)
    scopes: dict = field(default_factory=dict)
    bom_expressions: list = field(default_factory=list)


class MavenResolver:
    def __init__(self, verified_file):
        self.file = verified_file
        self.models = {}
        self.visiting = set()
        self.resolved = set()
        self.pom_budget = 32 * 1024 * 1024
        self.model_budget = 200000

    def load(self, gav):
        coordinate(*gav)
        if gav not in self.models:
            require(gav not in self.visiting and len(self.visiting) < 32, "Circular or overly deep parent/BOM chain.")
            self.visiting.add(gav)
            pom = self.file(location(gav, "pom"))
            size = pom.stat().st_size
            self.pom_budget -= size
            require(size <= 4 * 1024 * 1024 and self.pom_budget >= 0, "Oversized Maven POM graph.")
            text = pom.read_text(encoding="utf-8-sig")
            model = self.model(xml(text), gav)
            self.models[gav] = model
            self.visiting.remove(gav)
        return self.models[gav]

    def model(self, root, gav=None):
        require(root.tag == "project", "Expected a Maven project.")
        own = {e.tag: (e.text or "").strip() for e in root.findall("properties/*")}
        property_keys = set(own)
        parent = root.find("parent")
        base = Model()
        if parent is not None:
            parent_gav = tuple(literal(parent.findtext(tag, ""), own) for tag in ("groupId", "artifactId", "version"))
            base = self.load(parent_gav)
            for tag, val in zip(("groupId", "artifactId", "version"), parent_gav):
                own["project.parent." + tag] = own["parent." + tag] = val
        props = {**base.properties, **own}
        for tag in ("groupId", "artifactId", "version"):
            val = literal(root.findtext(tag, props.get("parent." + tag, "")), props)
            props[tag] = props["project." + tag] = props["pom." + tag] = val
        props["project.packaging"] = root.findtext("packaging", "jar")
        prerequisite = root.findtext("prerequisites/maven")
        if prerequisite:
            props["project.prerequisites.maven"] = literal(prerequisite, props)
        if gav:
            require(gav == tuple(props[key] for key in ("groupId", "artifactId", "version")),
                    "Maven POM returned different coordinates.")
        model = Model(props, dict(base.versions), base.dependencies + root.findall("dependencies/dependency"),
                      dict(base.plugin_versions), base.plugins + root.findall("build/plugins/plugin"), dict(base.scopes))
        imports = {}
        explicit = {}
        # Maven interpolates inherited BOM properties after child overrides are applied.
        # Re-resolve only changed expressions and leave siblings' cached models untouched.
        for expression, original in base.bom_expressions:
            inherited = tuple(literal(value, props) for value in expression)
            if inherited != original and property_keys.intersection(re.findall(r"\$\{([^}]+)\}", " ".join(expression))):
                resolved = self.load(inherited)
                imports.update(resolved.versions)
                model.scopes.update(resolved.scopes)
                original = inherited
            model.bom_expressions.append((expression, original))
        for item in root.findall("dependencyManagement/dependencies/dependency"):
            group = literal(item.findtext("groupId", ""), props)
            name = literal(item.findtext("artifactId", ""), props)
            version = literal(item.findtext("version", ""), props)
            if item.findtext("scope") == "import" and item.findtext("type") == "pom":
                expression = tuple(item.findtext(tag, "") for tag in ("groupId", "artifactId", "version"))
                if any("${" in value for value in expression):
                    model.bom_expressions.append((expression, (group, name, version)))
                bom = self.load((group, name, version))
                for key, value in bom.scopes.items():
                    model.scopes.setdefault(key, value)
                for key, value in bom.versions.items():
                    imports.setdefault(key, value)
            else:
                if version:
                    explicit[(group, name)] = version
                if item.find("scope") is not None:
                    model.scopes[(group, name)] = literal(item.findtext("scope"), props)
        model.versions.update(imports)
        model.versions.update(explicit)
        for item in root.findall("build/pluginManagement/plugins/plugin"):
            group, name, version = self.plugin(item, props)
            if version:
                model.plugin_versions[(group, name)] = version
        self.model_budget -= (len(props) + len(model.versions) + len(model.dependencies) + len(model.plugins)
                              + len(model.plugin_versions) + len(model.scopes) + len(model.bom_expressions))
        require(self.model_budget >= 0, "Maven model is too large.")
        return model

    @staticmethod
    def plugin(item, props):
        return (literal(item.findtext("groupId", "org.apache.maven.plugins"), props),
                literal(item.findtext("artifactId", ""), props),
                literal(item.findtext("version", ""), props))

    def defaults(self, packaging, maven):
        # Read the actual lifecycle bindings from this Maven version rather than pinning a guessed plugin list.
        if packaging == "pom":
            return {}
        require(maven and maven.startswith("3."), "Maven 3 toolchain lock needed for lifecycle plugins.")
        core = self.file(location(("org.apache.maven", "maven-core", maven), "jar"))
        with zipfile.ZipFile(core) as jar:
            item = jar.getinfo("META-INF/plexus/default-bindings.xml")
            require(0 < item.file_size < 1024 * 1024, "Unexpected Maven lifecycle metadata size.")
            components = xml(jar.read(item).decode("utf-8"))
        defaults = {}
        for component in components.findall("components/component"):
            if component.findtext("role-hint") != packaging:
                continue
            for phase in component.findall("configuration/lifecycles/lifecycle/phases/*"):
                if phase.tag in ("install", "deploy", "verify", "integration-test", "post-integration-test"):
                    continue
                for binding in (phase.text or "").strip().split(","):
                    group, name, version, _ = binding.strip().split(":")
                    defaults[(group, name)] = version
        require(defaults, "Unsupported Maven packaging or lifecycle.")
        return defaults

    def dependency(self, item, model, overrides, excludes, depth, direct_plugin=False):
        props = model.properties
        group = literal(item.findtext("groupId", ""), props)
        name = literal(item.findtext("artifactId", ""), props)
        key = group, name
        scope = literal(item.findtext("scope", model.scopes.get(key, "compile")), props)
        # Optional direct dependencies belong to the plugin itself, not to its consumers.
        optional = item.findtext("optional") == "true" and not direct_plugin
        if key in excludes or (depth and (scope in ("test", "provided") or optional)):
            return
        require(scope in ("test", "provided", "runtime", "compile"), "Unsupported Maven scope.")
        version = literal(item.findtext("version", model.versions.get(key, "")), props)
        if depth and not direct_plugin:
            version = overrides.get(key, version)
        kind = literal(item.findtext("type", "jar"), props)
        classifier = literal(item.findtext("classifier", "tests" if kind == "test-jar" else ""), props)
        blocked = {(e.findtext("groupId"), e.findtext("artifactId")) for e in item.findall("exclusions/exclusion")}
        self.artifact(coordinate(group, name, version), kind, classifier, overrides, excludes | blocked, depth + 1)

    def artifact(self, gav, kind, classifier, overrides, excludes, depth):
        require(depth <= 48, "Dependency graph exceeds Maven depth limit.")
        model = self.load(gav)
        if kind == "pom":
            return
        require(kind in ("jar", "maven-plugin", "test-jar", "bundle", "aar"), "Unsupported Maven artifact type.")
        self.file(location(gav, "aar" if kind == "aar" else "jar", classifier))
        # Each plugin resolves its transitive classpath with its own dependency management.
        # Model dictionaries live in the resolver for the full traversal.
        plugin_root = kind == "maven-plugin" and depth == 1
        if plugin_root:
            overrides = model.versions
        key = (gav, classifier, frozenset(excludes), id(overrides) if overrides else None)
        if key in self.resolved:
            return
        require(len(self.resolved) < 4096, "Too many Maven dependencies.")
        self.resolved.add(key)
        for item in model.dependencies:
            self.dependency(item, model, overrides, excludes, depth, direct_plugin=plugin_root)

    def project(self, text, maven):
        root = xml(text)
        require(root.find("modules") is None and root.find("build/extensions") is None,
                "Multi-module builds and build extensions require explicit dependencies.")
        model = self.model(root)
        for item in model.dependencies:
            self.dependency(item, model, model.versions, set(), 0)
        engines = {gav[2] for gav, *_ in self.resolved if gav[:2] == ("org.junit.platform", "junit-platform-engine")}
        plugins = self.defaults(root.findtext("packaging", "jar"), maven)
        for key in plugins:
            plugins[key] = model.plugin_versions.get(key, plugins[key])
        for item in model.plugins:
            group, name, version = self.plugin(item, model.properties)
            key = group, name
            plugins[key] = version or model.plugin_versions.get(key, plugins.get(key, ""))
            for dependency in item.findall("dependencies/dependency"):
                self.dependency(dependency, model, {}, set(), 0)
        for (group, name), version in plugins.items():
            self.artifact(coordinate(group, name, version), "maven-plugin", "", {}, set(), 1)
            # Surefire discovers the JUnit Platform provider at test execution time.
            # Stage only the pinned plugin generation and the project's actual engine versions.
            if (group, name) == ("org.apache.maven.plugins", "maven-surefire-plugin") and engines and version.startswith("3."):
                self.artifact(("org.apache.maven.surefire", "surefire-junit-platform", version), "jar", "", {}, set(), 1)
                for engine in sorted(engines):
                    self.artifact(("org.junit.platform", "junit-platform-launcher", engine), "jar", "", {}, set(), 1)

    def gradle(self, text):
        # Dependency locks already enumerate selected transitive coordinates. Maven parent POMs
        # and BOMs still need to be present for Gradle to read descriptors offline.
        seen = set()
        for line in text.splitlines():
            if not line or line.startswith(("#", "empty=")):
                continue
            gav, separator, configurations = line.partition("=")
            require(separator and configurations and gav.count(":") == 2, "Expected a standard gradle.lockfile.")
            key = coordinate(*gav.split(":"))
            if key not in seen:
                self.load(key)
                seen.add(key)
                if self.models[key].properties.get("project.packaging") != "pom":
                    self.file(location(key, "jar"))
