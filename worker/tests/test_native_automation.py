"""Exercise the Web recipe, protection hooks, real SPK packer and zero-config Worker as one pipeline."""
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest

from sspks.packaging import sspks_package as package
from tests.test_accept_openapi import resource_document

WORKER = Path(__file__).resolve().parents[1]
NATIVE_RECIPE = """
import { nativeServiceScript, nativeUpgradePolicy } from "./web/src/utils/nativeServiceScript.ts";
const dataDirectory = "";
console.log(JSON.stringify({
    serviceScript: nativeServiceScript("python3 -B service.py", dataDirectory, "", 180, "sspks-native"),
    upgradePolicy: nativeUpgradePolicy(dataDirectory),
    cleanupAfterUpgrade: false,
}));
"""

# This entirely local test application will not serve requests if the protected directory,
# retained snapshot or upgraded/rolled-back version differs from what the service observes.
APPLICATION = '''
import hashlib
from http.server import BaseHTTPRequestHandler, HTTPServer
import json, os, sqlite3, tarfile
from pathlib import Path

root = Path(os.environ["SYNOPKG_PKGVAR"])
version = Path("version").read_text()
assert version == os.environ["SYNOPKG_PKGVER"]
database = Path(os.path.expandvars(json.loads(Path("config.json").read_text())["database"]))
assert database.parent == Path(os.environ["SPK_DATA_DIR"]) == root / "data"
snapshots = list((root / ".sspks-snapshots").glob("*.tar"))
if version == "2-1":
    archive, = snapshots
    receipt = json.loads(archive.with_suffix(".json").read_text())
    assert receipt["package"] == os.environ["SYNOPKG_PKGNAME"]
    assert receipt["version"] == version
    assert hashlib.sha256(archive.read_bytes()).hexdigest() == receipt["sha256"]
    with tarfile.open(archive) as snapshot:
        assert snapshot.extractfile("data/notes.db").read() == database.read_bytes()
else:
    assert not snapshots

db = sqlite3.connect(database)
db.execute("CREATE TABLE IF NOT EXISTS notes(title text not null)")
db.commit()

class Service(BaseHTTPRequestHandler):
    def reply(self, status, body):
        self.send_response(status)
        self.end_headers()
        self.wfile.write(json.dumps(body).encode())

    def do_POST(self):
        assert self.path == "/api/notes" and version == "1-1"
        title = json.loads(self.rfile.read(int(self.headers["Content-Length"])))["title"]
        assert len(title) == 24
        row = db.execute("INSERT INTO notes VALUES (?)", (title,)).lastrowid
        db.commit()
        self.reply(201, {"data":{"id":row}})

    def do_GET(self):
        if self.path == "/health":
            self.reply(200, {"ok":True})
            return
        assert self.path.startswith("/api/notes/")
        key = int(self.path.split("/")[-1])
        title, = db.execute("SELECT title FROM notes WHERE rowid = ?", (key,)).fetchone()
        self.reply(200, {"result":{"title":title}})

HTTPServer(("127.0.0.1", int(os.environ["PORT"])), Service).serve_forever()
'''


@unittest.skipUnless(os.getenv("SSPKS_ACCEPTANCE_INTEGRATION") == "1", "requires Node 22 and isolated Docker")
class NativeAutomationTest(unittest.TestCase):
    def build(self, folder, pipeline, version):
        workspace = folder / version
        payload = workspace / "payload"
        app = payload / "sspks-native"
        app.mkdir(parents=True)
        (app / "service.py").write_text(APPLICATION)
        (app / "version").write_text(version)
        (app / "config.json").write_text(json.dumps({"database": "$SPK_DATA_DIR/notes.db"}))
        spec = resource_document()
        spec.pop("servers")
        spec["paths"] = {"/api" + path: operation for path, operation in spec["paths"].items()}
        spec["paths"]["/health"] = {"get": {"responses": {"200": {"description": "Ready"}}}}
        (app / "openapi.json").write_text(json.dumps(spec))

        metadata = package.prepare_package_metadata(workspace, pipeline, version)
        package.rehearse_upgrade(metadata, pipeline["upgradePolicy"], pipeline["cleanupAfterUpgrade"])
        scripts = metadata / "scripts"
        self.assertEqual(pipeline["serviceScript"], (scripts / "sspks-original-start-stop-status").read_text())
        self.assertRegex((scripts / "sspks-upgrade").read_text(),
                         r"# SSPKS-ACCEPTANCE-V1 RETAIN\n# SSPKS-REHEARSAL-V1 [0-9a-f]{64}\n\Z")
        self.assertTrue((scripts / "sspks-restore").is_file())
        spk = folder / (version + ".spk")
        subprocess.run([sys.executable, "-B", WORKER / "package-spk.py", payload, metadata, spk],
                       check=True, timeout=30)
        package.validate_spk(spk, metadata, native=True)
        return spk, hashlib.sha256(spk.read_bytes()).hexdigest()

    def test_web_native_recipe_survives_packaging_upgrade_and_restore(self):
        pipeline = json.loads(subprocess.check_output(
            ["node", "--experimental-strip-types", "--input-type=module", "-e", NATIVE_RECIPE],
            cwd=WORKER.parent, timeout=20))
        self.assertEqual(["data"], pipeline["upgradePolicy"]["paths"])
        pipeline.update(template="native", packageInfo='package="new-fixture"\nversion="0-1"\n'
                        'arch="x86_64"\nadminport="18901"\n')
        with tempfile.TemporaryDirectory() as location:
            folder = Path(location).resolve()
            old, old_digest = self.build(folder, pipeline, "1-1")
            new, new_digest = self.build(folder, pipeline, "2-1")
            db = folder / "baseline.db"
            with closing(sqlite3.connect(db)) as connection:
                connection.execute("CREATE TABLE spk_artifacts(id,version,sha256,size_bytes,arch,package_id,state)")
                connection.execute("INSERT INTO spk_artifacts VALUES ('1-1','1-1',?,?,'x86_64','new-fixture','PUBLISHED')",
                                   (old_digest, old.stat().st_size))
                connection.commit()
            db.chmod(0o400)
            before = db.read_bytes()
            policy, output = folder / "policy.json", folder / "report.json"
            policy.write_text("{}")
            env = dict(os.environ, SPK_UPGRADE_DATABASE=str(db), SPK_UPGRADE_ARTIFACTS=str(folder),
                       SPK_UPGRADE_DATA_ROOT=str(folder))
            result = subprocess.run([sys.executable, "-B", WORKER / "sspks_acceptance.py",
                                     "--policy", policy, "--artifact", new, "--sha256", new_digest,
                                     "--output", output], env=env, timeout=250, capture_output=True, text=True)
            self.assertEqual(before, db.read_bytes())
            self.assertEqual(old_digest, hashlib.sha256(old.read_bytes()).hexdigest())
            self.assertTrue(output.exists(), result.stderr)
            report = json.loads(output.read_bytes())
            self.assertEqual(0, result.returncode, [report["checks"], report["diagnostics"]])
            self.assertEqual(("CROSS", "1-1", "PASSED"), (report["scope"], report["previousVersion"], report["status"]))
            self.assertEqual(["data"], report["plan"]["dataPaths"])
            self.assertEqual(["data/notes.db"], report["plan"]["sqlitePaths"])
            self.assertNotIn("entrypoint", report["plan"])
            self.assertNotIn("extension", report["capabilities"])
            passed = {r["id"] for r in report["checks"] if r["status"] == "PASSED"}
            self.assertTrue({"process", "http", "files", "sqlite", "upgrade", "restart", "backup", "business",
                             "api.resource1_create", "api.resource1_verify", "api.resource1_restart",
                             "api.resource1_restore"} <= passed, report["checks"])


if __name__ == "__main__":
    unittest.main()
