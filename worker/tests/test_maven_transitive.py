"""Static Maven dependency and lifecycle resolution from pinned input files."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import xml.etree.ElementTree as ET
import zipfile

from sspks.build.sspks_maven import MavenResolver, Model, xml
from sspks.runtime.sspks_core import DependencyArchiveError


def dependency(name, version):
    return (f"<dependencies><dependency><groupId>org.example</groupId><artifactId>{name}</artifactId>"
            f"<version>{version}</version></dependency></dependencies>")


class MavenTransitiveTest(unittest.TestCase):
    def resolve(self, version, name="module", direct=False):
        with TemporaryDirectory() as folder:
            self.files = []
            bridge = dependency("bridge", "2.0")
            transitive = dependency(name, version)

            def read(path):
                self.files.append(path)
                target = Path(folder, path)
                target.parent.mkdir(parents=True, exist_ok=True)
                _, _, artifact, number, _ = path.split("/")
                target.write_text(
                    f"<project><groupId>org.example</groupId><artifactId>{artifact}</artifactId>"
                    f"<version>{number}</version>{transitive if artifact == 'bridge' else ''}</project>")
                return target

            resolver = MavenResolver(read)
            deps = transitive if direct else bridge
            return resolver.project(f"<project><packaging>pom</packaging>{deps}</project>", None)

    def test_bounded_transitive_ranges_pin_the_included_lower_release(self):
        for name, version, expected in (("lib-a", "[1.81,1.82)", "1.81"), ("codec", "[2.9,2.10]", "2.9")):
            with self.subTest(version=version):
                indexes = self.resolve(version, name)
                metadata = ET.fromstring(indexes[f"org/example/{name}/maven-metadata-local.xml"])
                self.assertEqual([expected], [tag.text for tag in metadata.findall("versioning/versions/version")])
                self.assertIn(f"org/example/{name}/{expected}/{name}-{expected}.jar", self.files)
                self.assertNotIn("metadata", " ".join(self.files))

    def test_unsafe_or_ambiguous_ranges_never_fetch_a_coordinate(self):
        for version in ("[1.0,)", "(1.0,2.0]", "[1.3,1.1)", "[1,1.0)", "[0,1-SNAPSHOT]",
                        "[1,2),[3,4)", "[1,../x)", "[2.0,RELEASE]", "[1,2]x"):
            with self.subTest(version=version), self.assertRaises(DependencyArchiveError):
                self.resolve(version)
            self.assertFalse(any("/module/" in path for path in self.files))
        with self.assertRaises(DependencyArchiveError):
            self.resolve("[1.1,1.2)", direct=True)
        self.assertFalse(self.files)

    def test_classifier_and_test_jar_do_not_hide_default_runtime_jar(self):
        paths = []
        resolver = MavenResolver(paths.append)
        resolver.models[("org.example", "core", "1")] = Model()
        entries = "".join(
            f"<dependency><groupId>org.example</groupId><artifactId>core</artifactId>"
            f"<version>{i}</version>{attrs}</dependency>"
            for i, attrs in enumerate(("", "<type>test-jar</type><scope>test</scope>",
                                       "<classifier>docs</classifier><scope>provided</scope>"), start=1))
        model = resolver.model(xml(f"<project><dependencyManagement><dependencies>{entries}</dependencies>"
                                   "</dependencyManagement></project>"))
        resolver.dependency(xml("<dependency><groupId>org.example</groupId><artifactId>core</artifactId></dependency>"),
                            model, {}, set(), 1)
        self.assertEqual(paths, ["org/example/core/1/core-1.jar"])

    def test_locked_jdk_activates_matching_profile_only(self):
        root = xml("<project><profiles>" + "".join(
            f"<profile><activation><jdk>{selector}</jdk>{extra}</activation>"
            f"{dependency(name, '1.0')}</profile>"
            for name, selector, extra in (("old", "[9,17)", ""), ("new", "[17,)", ""),
                                          ("custom", "[17,)", "<property><name>test</name></property>")))
                   + "</profiles></project>")
        for jdk, selected in (("21.0.13.1", ["new"]), ("11", ["old"]), ("8", []), (None, [])):
            model = MavenResolver(None, jdk=jdk).model(root)
            self.assertEqual(selected, [item.findtext("artifactId") for item in model.dependencies])

    def test_child_property_overrides_managed_library_without_mutating_siblings(self):
        resolver = MavenResolver(None)
        parent = resolver.model(xml("""
            <project><properties><lib.version>1.0</lib.version></properties>
            <dependencyManagement><dependencies><dependency>
              <groupId>org.example</groupId><artifactId>library</artifactId><version>${lib.version}</version>
            </dependency></dependencies></dependencyManagement></project>"""))
        resolver.models[("org.example", "parent", "1")] = parent
        for own, target in (("<lib.version>2.0</lib.version>", "2.0"), ("", "1.0")):
            child = resolver.model(xml(f"""
                <project><parent><groupId>org.example</groupId><artifactId>parent</artifactId>
                <version>1</version></parent><properties>{own}</properties></project>"""))
            self.assertEqual(child.versions[("org.example", "library")], target)

    def test_lifecycle_provider_uses_verified_versions_for_jar_and_war(self):
        with TemporaryDirectory() as folder:
            library = Path(folder, "core.jar")
            resource = "org/apache/maven/lifecycle/providers/plugin-versions.properties"
            with zipfile.ZipFile(library, "w") as jar:
                jar.writestr(resource, "# provider versions\n" + "".join(
                    f"maven-{name}-plugin={i}.1\n"
                    for i, name in enumerate(("resources", "compiler", "surefire", "jar", "war", "deploy"), start=1)))
            for packaging, expected in (("jar", "4.1"), ("war", "5.1")):
                defaults = MavenResolver(lambda _: library).defaults(packaging, "3.10.3")
                self.assertEqual(defaults["org.apache.maven.plugins", f"maven-{packaging}-plugin"], expected)
                self.assertEqual(len(defaults), 4)
            with zipfile.ZipFile(library, "w") as jar:
                jar.writestr(resource, "maven-jar-plugin=LATEST\n")
            with self.assertRaises(DependencyArchiveError):
                MavenResolver(lambda _: library).defaults("jar", "3.10.3")
