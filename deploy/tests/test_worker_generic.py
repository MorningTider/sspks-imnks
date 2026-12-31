"""Guard production code and release paths against package-specific behavior."""
from contextlib import closing
from pathlib import Path
import json
import re
import sqlite3
import sys
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
CONFIG = ROOT / "worker/sspks/config"
DECLARATIONS = {CONFIG / name for name in ("acceptance-extensions.json", "upgrade-contracts.json")}
SOURCE_DIRS = ("server/src/main", "web/src", "worker", "deploy")
# Check both sides of comparisons. Matching two variables (input vs expected) is intentional.
KEY = (r"(?:package(?:_?(?:id|name))?|repo(?:sitory)?(?:_?(?:url|owner))?|"
       r"git_?owner|organization|(?:project|upstream|repository|repo)\.owner|"
       r"(?:project|service|device)_?(?:id|name)|upstream_?(?:id|name|url)|"
       r"target_?model|git_?branch|branch_?name|(?:release_?)?tag_?prefix)")
IDENTITY = (rf"(?:(?:get_?)?{KEY}(?:\(\))?|(?:project|device|service)\.(?:id|name)(?:\(\))?|"
            rf"""\w+\[\s*["']{KEY}["']\s*\]|(?:get|path)\(\s*["']{KEY}["']\s*\)(?:\.asText\(\))?)""")
LITERAL = r"""["']\w[^"'\n]*["']"""
COMPARISON = re.compile(
    rf"\b{IDENTITY}\s*(?:[!=]={{1,2}}\s*|\.\s*equals(?:IgnoreCase)?\(\s*|in\s+[({{\[]\s*){LITERAL}"
    rf"|{LITERAL}\s*(?:[!=]={{1,2}}\s*|\.\s*equals(?:IgnoreCase)?\(\s*)(?:\w+\.)*{IDENTITY}(?!\w)"
    rf"|\bswitch\s*\(\s*(?:\w+\.)*{IDENTITY}\s*\)"
    rf"""|\b{IDENTITY}\s*\.(?:contains|includes)\(\s*["'][\w.-]+/[\w.-]+["']"""
    rf"|\bObjects\.equals\(\s*(?:\w+\.)*{IDENTITY}\s*,\s*{LITERAL}"
    rf"|\bObjects\.equals\(\s*{LITERAL}\s*,\s*(?:\w+\.)*{IDENTITY}\s*\)"
    rf"|\b(?:Set|List)\.of\(\s*{LITERAL}(?:\s*,\s*{LITERAL})*\s*\)\.contains\(\s*(?:\w+\.)*{IDENTITY}\s*\)"
    rf"""|\b{IDENTITY}\s*\.endsWith\(\s*["']/[\w./-]+["']\s*\)"""
    rf"|\b(?:where|and|or)\s+(?:\w+\.)?{IDENTITY}\s*=\s*{LITERAL}"
    rf"""|\b{IDENTITY}\s*\.(?:startsWith|contains|includes)\(\s*["']https?://[^/'\" ]+/[^/'\" ]+/""",
    re.I)

# Restrict literal assignments to business fields. Dependency coordinates such as
# compose-policy.json's packageId are configuration, not selected target packages.
DEFAULT = re.compile(
    rf"\b(?:device_?id|project_?id|package_?id|target_?model|repo(?:sitory)?_?url)\b[ \t]*[:=]\s*{LITERAL}"
    r"""|\brepo(?:sitory)?\b[ \t]*[:=]\s*["']https://[\w.-]+(?::\d+)?/[\w.-]+/[\w.-]+"""
    rf"""|["'](?:device_?id|project_?id|repository_?url|target_?model)["']\s*:\s*{LITERAL}""",
    re.I)


def identifiers():
    # Independent of the production configuration, which must be empty for new installs.
    return re.compile(r"qbittorrent|siyuan|emby|moviepilot|postgresql18|bookorbit", re.I)


def candidates():
    yield ROOT / "compose.yaml"
    yield ROOT / "web/index.html"
    yield ROOT / "web/vite.config.js"
    yield ROOT / "server/pom.xml"
    for directory in SOURCE_DIRS:
        for path in (ROOT / directory).rglob("*"):
            relative = path.relative_to(ROOT)
            if ("__pycache__" in relative.parts or relative.parts[:2] == ("worker", "tests")
                    or relative.parts[:2] == ("deploy", "tests")
                    or path in DECLARATIONS or path.suffix == ".md"):
                continue
            yield path


class PlatformBoundaryTest(unittest.TestCase):
    def test_project_policy_accepts_the_same_builtin_tools_as_the_worker(self):
        with patch.object(sys, "path", [str(ROOT / "worker"), *sys.path]):
            from sspks.build.sspks_catalog import ALIASES
            from sspks.build.sspks_environment import COMMANDS
        self.assertLessEqual(set(ALIASES.values()), set(COMMANDS))
        expected = set(COMMANDS) | set(ALIASES)
        for path, variable in (
                ("web/src/components/ProjectEnvironmentPolicy.vue", "knownTools"),
                ("server/src/main/java/com/morningtider/spk/build/service/impl/BuildEnvironmentServiceImpl.java", "KNOWN")):
            with self.subTest(path=path):
                source = (ROOT / path).read_text(encoding="utf-8")
                names = re.search(rf'\b{variable}\s*=\s*(?:new Set|Set\.of)\s*\(\s*"([^"]+)"\s*\.split\(', source)
                self.assertIsNotNone(names, "请核对项目环境工具清单的来源")
                self.assertCountEqual(expected, names.group(1).split())

    def test_distribution_contains_no_preselected_projects(self):
        self.assertEqual({"bindings": {}, "profiles": {}, "migrations": {}},
                         json.loads((CONFIG / "acceptance-extensions.json").read_text()))
        self.assertEqual({}, json.loads((CONFIG / "upgrade-contracts.json").read_text()))

    def test_install_and_restart_do_not_seed_projects_or_override_local_choices(self):
        schema = (ROOT / "server/src/main/resources/db/schema.sql").read_text(encoding="utf-8")
        projects = [("alpha", "first", "https://forge.example/a/one", "BRANCH", "trunk", ""),
                    ("beta", "second", "https://git.example/other/team/two.git", "LATEST_TAG", "v", "")]
        columns = "id, name, repository, source, ref_name, fallback_branch"
        with closing(sqlite3.connect(":memory:")) as db:
            db.executescript(schema)
            for table in ("upstream_projects", "upstream_workflows", "upstream_schedules",
                          "spk_upstream_resource_revisions", "spk_artifacts", "spk_devices",
                          "spk_project_environment_policies", "spk_external_sources", "spk_worker_pools"):
                self.assertEqual(0, db.execute(f"SELECT count(*) FROM {table}").fetchone()[0], table)
            for table in ("platform_network_catalog", "spk_dependency_catalog"):
                self.assertEqual([(0, "")], db.execute(f"SELECT revision, content FROM {table}").fetchall())
            self.assertEqual([(0, "[]")], db.execute("SELECT revision, groups_json FROM spk_dependency_sources").fetchall())
            db.executemany(f"INSERT INTO upstream_projects({columns}) VALUES(?,?,?,?,?,?)", projects)
            db.executescript(schema)
            self.assertEqual(projects, db.execute(f"SELECT {columns} FROM upstream_projects ORDER BY id").fetchall())

    def test_distribution_uses_capabilities_and_external_declarations(self):
        pattern = identifiers()
        violations = []
        for path in candidates():
            relative = path.relative_to(ROOT)
            if pattern.search(str(relative)):
                violations.append(str(relative))
            if not path.is_file() or path.suffix in (".png", ".ico", ".woff2"):
                continue
            content = path.read_bytes()
            if b"\x00" in content:
                continue
            source = content.decode()
            for rule in (pattern, COMPARISON, DEFAULT):
                for match in rule.finditer(source):
                    number = source.count("\n", 0, match.start()) + 1
                    violations.append(f"{relative}:{number}")
        self.assertEqual([], violations, "请将项目特例迁移到可信配置，并按能力选择执行器")

    def test_literal_comparisons_also_cover_unregistered_packages(self):
        for expression in ('package_id == "new-target"', '"NewTarget".equals(packageId)',
                           'projectId !== "another"', "repositoryUrl == 'https://example.test/repo'",
                           'task.getPackageId().equalsIgnoreCase("NewTarget")',
                           '"NewTarget".equals(job.getPackageName())',
                           'Objects.equals(input.repository(), "example/project")',
                           'Objects.equals("demo", job.getServiceName())',
                           'Set.of("demo", "other").contains(input.getPackageId())',
                           'repo.endswith("/test.git")', "WHERE p.package_id = 'demo'",
                           'project.repository().startsWith("https://example.test/org/project")',
                           'package_id in {"demo", "other"}', 'repo == "owner/name"',
                           'switch (input.getPackageId())', 'repository.contains("team/app")',
                           'entry["package_id"] == "alpha"', 'obj.path("projectId").asText().equals("beta")',
                           'request.get("repository") == "example/team"', 'device.id === "lab-nas"',
                           'project.name === "示例"', 'input.getBranchName()\n   .equals("edge")',
                           'Objects.equals(\n  task.getDeviceId(),\n  "device-1")',
                           'releaseTagPrefix === "custom-v"', 'targetModel == "synology_test_123"',
                           'repository.owner === "team"', 'repo_owner == "org"', 'organization == "org"'):
            self.assertRegex(expression, COMPARISON)
        self.assertNotRegex("packageId.equals(declaration.id())", COMPARISON)
        self.assertNotRegex('row["package_id"] == options["package_id"]', COMPARISON)
        self.assertNotRegex("device.id === selected.deviceId", COMPARISON)
        self.assertNotRegex('repository.startsWith("https://example.test/")', COMPARISON)
        self.assertNotRegex('repo.endsWith(".git")', COMPARISON)
        self.assertNotRegex("WHERE p.package_id = #{packageId}", COMPARISON)

    def test_literal_defaults_are_distinct_from_protocol_declarations(self):
        for expression in ('const packageId = "fixed"', 'projectId: "one"',
                           'repository = "https://git.example/team/project.git"',
                           'repositoryUrl = "https://forge.example/team/one"', '{"deviceId":"office"}'):
            self.assertRegex(expression, DEFAULT)
        for expression in ('packageId: request.packageId', 'deviceId = selected.id', 'projectId = ""',
                           'type = "RELEASE"', '{"packageId":"ContainerManager","minimumBuild":"1432"}'):
            self.assertNotRegex(expression, DEFAULT)


if __name__ == "__main__":
    unittest.main()
