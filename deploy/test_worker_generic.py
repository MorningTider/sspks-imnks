"""Guard production code and release paths against package-specific behavior."""
from pathlib import Path
import json
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
CONFIG = ROOT / "worker/sspks/config"
DECLARATIONS = {CONFIG / name for name in ("acceptance-extensions.json", "upgrade-contracts.json")}
SOURCE_DIRS = ("server/src/main", "web/src", "worker", "deploy")
# Check both sides of comparisons. Matching two variables (input vs expected) is intentional.
IDENTITY = r"(?:package(?:_?(?:id|name))?|repo(?:sitory)?_?url|project_?id)(?:\(\))?"
LITERAL = r"""["'][a-z0-9_][^"'\n]*["']"""
COMPARISON = re.compile(
    rf"\b{IDENTITY}\s*(?:[!=]={{1,2}}\s*|\.equals(?:IgnoreCase)?\(\s*){LITERAL}"
    rf"|{LITERAL}\s*(?:[!=]={{1,2}}\s*|\.equals(?:IgnoreCase)?\(\s*){IDENTITY}\b", re.I)


def identifiers():
    ids = set(json.loads((CONFIG / "upgrade-contracts.json").read_bytes()))
    ids.update(json.loads((CONFIG / "acceptance-extensions.json").read_bytes())["bindings"])
    names = {re.sub(r"(-native|ServerSSPKS)$", "", item, flags=re.I) for item in ids}
    return re.compile("|".join(map(re.escape, sorted(names | ids))), re.I)


def candidates():
    yield ROOT / "compose.yaml"
    for directory in SOURCE_DIRS:
        for path in (ROOT / directory).rglob("*"):
            relative = path.relative_to(ROOT)
            if ("__pycache__" in relative.parts or relative.parts[:2] == ("worker", "tests")
                    or (directory == "deploy" and path.name.startswith("test_"))
                    or path in DECLARATIONS or path.suffix == ".md"):
                continue
            yield path


class PlatformBoundaryTest(unittest.TestCase):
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
                           'projectId !== "another"', "repositoryUrl == 'https://example.test/repo'"):
            self.assertRegex(expression, COMPARISON)
        self.assertNotRegex("packageId.equals(declaration.id())", COMPARISON)


if __name__ == "__main__":
    unittest.main()
