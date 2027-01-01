"""Native delivery derives its inputs from static declarations in the checkout."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock

from sspks.build import sspks_native_delivery as native


class NativeDeliveryTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.src = Path(folder.name)

    def write(self, name, value):
        path = self.src / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(value)

    def test_root_and_command_module(self):
        self.write("go.mod", "module internal/demo/v3\n")
        self.write("cmd/sidebar/server.go", "package main\nfunc main() {}")
        self.assertEqual(native.plan(self.src)["target"], "./cmd/sidebar")
        self.write("cmd/window/other.go", "package main\nfunc main() {}")
        with self.assertRaises(ValueError):
            native.plan(self.src)
        self.write("action.go", "package main\nfunc main() {}")
        self.assertEqual(native.plan(self.src)["target"], ".")

    def test_select_only_offline_service(self):
        self.write("go.mod", "module examples")
        for name in ("portal", "poll"):
            self.write(name + "/go.mod", "module samples/" + name)
            self.write(name + "/serve.go", 'package main\nfunc main(){http.HandleFunc("/", fn);http.ListenAndServe(":8080",nil)}')
        with self.assertRaises(ValueError):
            native.plan(self.src)
        self.write("poll/remote.go", 'package main\nfunc query(){http.Head(url)}')
        self.assertEqual(native.plan(self.src)["dir"], "portal")

    def test_rust_selects_only_declared_or_unique_binary(self):
        self.write("Cargo.toml", '[package]\nname="gadget"')
        self.write("Cargo.lock", "version=4")
        self.write("src/bin/processor/main.rs", "fn main(){}")
        self.assertEqual(native.plan(self.src)["name"], "processor")
        self.write("src/main.rs", "fn main(){}")
        with self.assertRaises(ValueError):
            native.plan(self.src)
        self.write("Cargo.toml", '[package]\nname="gadget"\ndefault-run="gadget"')
        self.assertEqual(native.plan(self.src)["name"], "gadget")

    def test_submodule_selection(self):
        self.write("Makefile.am", "bin_PROGRAMS = codec")
        self.write("configure.ac", "AC_CONFIG_SUBDIRS([thirdparty/lower])")
        self.write(".gitmodules", "unused")
        ctx = Mock(plan=native.plan(self.src))
        native.prepare(ctx)
        ctx.submodule.assert_called_once_with("thirdparty/lower")
        self.write("configure.ac", "AC_CONFIG_SUBDIRS([../outside])")
        with self.assertRaises(ValueError):
            native.plan(self.src)

    def test_no_guessing_from_arbitrary_code(self):
        self.write("main.c", "int main(void){return 0;}")
        self.assertIsNone(native.plan(self.src))
        self.write("Makefile", "all: tool\ntool: main.c\n")
        self.assertEqual(native.plan(self.src)["name"], "tool")
        self.write("Makefile", "all: $(untrusted)\n")
        self.assertIsNone(native.plan(self.src))

    def test_go_minimum_toolchain_is_checked_before_download(self):
        self.write("go.mod", "module selected.example/main\ngo 1.22.1\ntoolchain go1.24.2\n")
        self.write("app.go", "package main\nfunc main() {}")
        spec = native.plan(self.src)
        self.assertEqual(spec["minimum_go"], "1.24.2")
        ctx = Mock(plan=spec, versions={"go": "1.23.5"})
        with self.assertRaises(ValueError):
            native.prepare(ctx)
        ctx.stage.assert_not_called()
        ctx.versions = {"go": "1.24.3"}
        ctx.stage.return_value = None
        native.prepare(ctx)
        ctx.stage.assert_called_once_with("go")
        self.assertIn("GOTOOLCHAIN=local", native.build(ctx))
        self.assertIn("GOPROXY=file:///deps/go", native.build(ctx))
        spec["target"] = "./cmd/../invalid"
        with self.assertRaises(ValueError):
            native.build(ctx)

    def test_native_library_and_header(self):
        self.write("CMakeLists.txt", "project(loglib VERSION 1)\nset(SOURCES loglib.c)\nadd_library(loglib ${SOURCES})")
        self.write("loglib.h", "const char *loglib_version(void);")
        self.write("loglib.c", '#include "loglib.h"')
        self.assertEqual(native.plan(self.src)["kind"], "library")
        self.write("CMakeLists.txt", "project(stream)\nadd_library(stream INTERFACE)")
        self.write("stream.h", "namespace stream {\n  Reader();\n  bool good() const;\n}")
        ctx = Mock(src=self.src, plan=native.plan(self.src))
        self.assertEqual(ctx.plan["kind"], "header")
        self.assertIn("stream::Reader", native.smoke(ctx))
        self.write("stream.h", "namespace stream {}")
        with self.assertRaises(ValueError):
            native.smoke(ctx)

    def test_cli_script_is_static_and_does_not_execute_untrusted_shell(self):
        self.write("Makefile", "all: utility\nutility: source.c")
        ctx = Mock(src=self.src, plan=native.plan(self.src))
        script = native.smoke(ctx)
        self.assertIn("def _exercise_program", script)
        compile("\n".join(script.splitlines()[1:-1]), "<trial>", "exec")
        ctx.plan["name"] = "tool; false"
        for method in (native.smoke, native.build):
            with self.assertRaises(ValueError):
                method(ctx)

    def test_help_and_version_alone_cannot_pass_runtime_verification(self):
        from unittest.mock import patch
        functions = {}
        exec(native._PROGRAM_PROBE, functions)
        outputs = [Mock(returncode=0, stdout="Usage: tool [--help] [--version]"),
                   Mock(returncode=0, stdout="tool 1.2.3")]
        with patch("subprocess.run", side_effect=outputs) as run, \
                patch("tempfile.mkdtemp", return_value=str(self.src)), patch("builtins.print"):
            with self.assertRaisesRegex(RuntimeError, "needs a functional probe"):
                functions["_exercise_program"]("./tool", False)
            self.assertEqual([call.args[0] for call in run.call_args_list],
                             [["./tool", "--help"], ["./tool", "--version"]])

    def test_offline_json_report_infers_stream_and_checks_counts(self):
        import json
        from unittest.mock import patch
        functions = {}
        exec(native._PROGRAM_PROBE, functions)
        calls = []
        summary = dict(requests=2, success=0.5, status_codes={"200": 1, "503": 1})

        def cli(args, *, input, **kwargs):
            calls.append(tuple(args[1:]))
            if args[-1] == "--type=json":
                self.assertEqual([r["code"] for r in map(json.loads, input.splitlines())], [200, 503])
            return Mock(returncode=0, stdout={
                ("--help",): "Usage: records --version\nreport command:",
                ("--version",): "reports v4",
                ("report", "--help"): "Supports JSON [default: stdin]\n--type text, json",
                ("report", "--type=json"): json.dumps(summary),
            }[calls[-1]])

        with patch("subprocess.run", side_effect=cli), patch("tempfile.mkdtemp", return_value=str(self.src)), patch("builtins.print"):
            functions["_exercise_program"]("./fake", False)
            self.assertEqual(len(calls), 4)
            summary["success"] = 1
            with self.assertRaisesRegex(RuntimeError, "counters"):
                functions["_exercise_program"]("./fake", False)
