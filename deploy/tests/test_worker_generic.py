"""Guard production code and release paths against package-specific behavior."""
from pathlib import Path
import json
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]
CONFIG = ROOT / "worker/sspks/config"
DECLARATIONS = {CONFIG / name for name in ("acceptance-extensions.json", "upgrade-contracts.json")}
SOURCE_DIRS = ("server/src/main", "web/src", "worker", "deploy")
# Check both sides of comparisons. Matching two variables (input vs expected) is intentional.
IDENTITY = (r"(?:get_?)?(?:package(?:_?(?:id|name))?|repo(?:sitory)?(?:_?url)?|"
            r"(?:project|service)_?(?:id|name)|upstream_?(?:id|name|url))(?:\(\))?")
LITERAL = r"""["'][a-z0-9_][^"'\n]*["']"""
COMPARISON = re.compile(
    rf"\b{IDENTITY}\s*(?:[!=]={{1,2}}\s*|\.equals(?:IgnoreCase)?\(\s*|in\s+[({{\[]\s*){LITERAL}"
    rf"|{LITERAL}\s*(?:[!=]={{1,2}}\s*|\.equals(?:IgnoreCase)?\(\s*)(?:\w+\.)*{IDENTITY}(?!\w)"
    rf"|\bObjects\.equals\(\s*(?:\w+\.)*{IDENTITY}\s*,\s*{LITERAL}"
    rf"|\bObjects\.equals\(\s*{LITERAL}\s*,\s*(?:\w+\.)*{IDENTITY}\s*\)"
    rf"|\b(?:Set|List)\.of\(\s*{LITERAL}(?:\s*,\s*{LITERAL})*\s*\)\.contains\(\s*(?:\w+\.)*{IDENTITY}\s*\)"
    rf"""|\b{IDENTITY}\s*\.endsWith\(\s*["']/[\w./-]+["']\s*\)"""
    rf"|\b(?:where|and|or)\s+(?:\w+\.)?{IDENTITY}\s*=\s*{LITERAL}"
    rf"""|\b{IDENTITY}\s*\.(?:startsWith|contains|includes)\(\s*["']https?://[^/'\" ]+/[^/'\" ]+/""",
    re.I)


def identifiers():
    ids = set(json.loads((CONFIG / "upgrade-contracts.json").read_bytes()))
    ids.update(json.loads((CONFIG / "acceptance-extensions.json").read_bytes())["bindings"])
    names = {re.sub(r"(-native|ServerSSPKS)$", "", item, flags=re.I) for item in ids}
    return re.compile("|".join(map(re.escape, sorted((names | ids) - {""}))) or r"(?!)", re.I)


def candidates():
    yield ROOT / "compose.yaml"
    for directory in SOURCE_DIRS:
        for path in (ROOT / directory).rglob("*"):
            relative = path.relative_to(ROOT)
            if ("__pycache__" in relative.parts or relative.parts[:2] == ("worker", "tests")
                    or relative.parts[:2] == ("deploy", "tests")
                    or path in DECLARATIONS or path.suffix == ".md"):
                continue
            yield path


class PlatformBoundaryTest(unittest.TestCase):
    def test_bundled_project_exceptions_are_explicit(self):
        # These six legacy bindings ship with the platform. Review changes separately
        # from the name scan, which intentionally excludes the declarations themselves.
        profiles = json.loads((CONFIG / "acceptance-extensions.json").read_bytes())
        contracts = json.loads((CONFIG / "upgrade-contracts.json").read_bytes())
        self.assertEqual({"qBittorrent": "queue", "siyuan-native": "notes",
                          "EmbyServerSSPKS": "media", "MoviePilot": "stores",
                          "postgresql18": "database"}, profiles["bindings"])
        self.assertEqual({"bookorbit-native": "drizzle-postgres"},
                         {name: rule["verifier"] for name, rule in contracts.items()})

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
            for number, line in enumerate(content.decode().splitlines(), 1):
                if pattern.search(line) or COMPARISON.search(line):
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
                           'package_id in {"demo", "other"}', 'repo == "owner/name"'):
            self.assertRegex(expression, COMPARISON)
        self.assertNotRegex("packageId.equals(declaration.id())", COMPARISON)
        self.assertNotRegex('repository.startsWith("https://example.test/")', COMPARISON)
        self.assertNotRegex('repo.endsWith(".git")', COMPARISON)
        self.assertNotRegex("WHERE p.package_id = #{packageId}", COMPARISON)


if __name__ == "__main__":
    unittest.main()
