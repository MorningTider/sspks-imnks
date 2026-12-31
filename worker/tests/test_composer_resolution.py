"""Resolve only production packages from authorized metadata, before any project code runs."""
import unittest

from sspks.build.sspks_composer import resolve_packages
from sspks.runtime.sspks_core import DependencyArchiveError


class ComposerResolutionTest(unittest.TestCase):
    def test_minified_release_constraints_and_transitive_pins(self):
        releases = {
            "org/app": [{"name": "org/app", "version": "v2.1.0", "require": {"php": "^9.0"}},
                        {"version": "2.0.1", "require": {"org/lib": "~1.2", "php": "^8.2"}}],
            "org/lib": [{"name": "org/lib", "version": "2.0.0", "require": {"other/unwanted": "*"}},
                        {"version": "1.8.3", "require": "__unset"}, {"version": "1.3.0"}],
        }

        def metadata(name):
            return {"minified": "composer/2.0", "packages": {name: releases[name]}}

        data = {"require": {"org/lib": "^1.0 || ^2.0", "org/app": "^2.0", "ext-json": "*"},
                "require-dev": {"ignored/dev": "*"}}
        result = resolve_packages(data, "8.4.1", metadata)
        self.assertEqual({p["name"]: p["version"] for p in result}, {"org/lib": "1.8.3", "org/app": "2.0.1"})
        self.assertNotIn("require", result[1])

    def test_conflicts_and_custom_repositories_do_not_fall_through(self):
        for data in [{"repositories": [{"type": "vcs"}]}, {"minimum-stability": "dev"},
                     {"config": {"vendor-dir": "/tmp/vendor"}}, {"config": {"platform": {"php": "9"}}},
                     {"require": {"../../name": "*"}}, {"require": {"new/sample": "dev-main"}}]:
            with self.subTest(data=data), self.assertRaises(DependencyArchiveError):
                resolve_packages(data, "8.2.1", lambda _: self.fail("Unexpected repository query"))
        with self.assertRaises(DependencyArchiveError):
            resolve_packages({"require": {"new/sample": "^1"}}, "8.2.1",
                             lambda name: {"packages": {name: [{"name": name, "version": "2.0.0"}]}})
