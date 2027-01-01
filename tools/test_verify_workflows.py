"""Check the batch verifier independently of the real HTTP queue and Docker."""
import json
from pathlib import Path
import runpy
import sqlite3
import tempfile
import unittest


runner = runpy.run_path(str(Path(__file__).with_name('verify-workflows.py')))


class WorkflowEvidenceTest(unittest.TestCase):
    def test_unavailable_preview_never_counts_as_a_receipt(self):
        for text in (None, '', 'SPK build archive 1', 'SPK build archive 1\n{"preview":null}',
                     'SPK build archive 1\n{"preview":"truncated"}'):
            self.assertEqual(runner['read_stages'](text), {})

    def test_identical_digest_on_an_earlier_failed_attempt_is_not_evidence(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            package = root / 'data/artifacts/item.spk'
            package.parent.mkdir(parents=True)
            package.write_bytes(b'spk')
            digest = runner['snapshot'](package)
            commit = 'f' * 40
            db = sqlite3.connect(root / 'data/platform.db')
            self.addCleanup(db.close)
            db.executescript("""
                CREATE TABLE spk_build_tasks(id, project_id, commit_sha, ref_name, state, artifact_id, pipeline_revision_id);
                CREATE TABLE spk_artifacts(id, state, sha256, size_bytes, package_id);
                CREATE TABLE spk_build_pipeline_revisions(id, template);
                CREATE TABLE spk_build_attempt_logs(task_id, attempt_id, output);
                CREATE TABLE spk_build_attempt_phases(task_id, attempt_id, stage, elapsed_millis, position);
                INSERT INTO spk_build_pipeline_revisions VALUES ('pipeline','auto-verify');
            """)
            db.execute("INSERT INTO spk_build_tasks VALUES ('task','project',?,'main','SUCCEEDED','item','pipeline')",
                       (commit,))
            db.execute("INSERT INTO spk_artifacts VALUES ('item','VERIFICATION_ONLY',?,3,'trial')", (digest,))
            row = dict(projectId='project', buildId='task')
            for index, state in enumerate(('failed', 'succeeded')):
                stages = {'fetch-source': 'Fresh Git checkout ' + commit, 'prepare-toolchain': '{}',
                          'validate-spk': f'SPK_AUTO_VERIFY {commit} {digest} SPK-PROBE-' + str(index)*32}
                content = 'SPK build archive 1\n' + json.dumps({'preview':'preview\n'+json.dumps(stages)})
                db.execute("INSERT INTO spk_build_attempt_logs VALUES ('task',?,?)", (index, content))
                db.execute("INSERT INTO spk_build_attempt_phases VALUES ('task',?,?,-1,-1)",
                           (index, 'attempt-' + state))
                for order, phase in enumerate(('fetch-source','prepare-toolchain','prepare-dependencies',
                                               'custom-stage-1','assemble-spk','validate-spk','upload-spk')):
                    db.execute("INSERT INTO spk_build_attempt_phases VALUES ('task',?,?,?,?)",
                               (index, phase, order, order))
                db.commit()
                self.assertEqual(runner['evidence'](root, row), state == 'succeeded')
            self.assertEqual(row['attempt'], 1)
            self.assertEqual(row['proof'], 'SPK-PROBE-' + '1'*32)
            package.write_bytes(b'bad')
            self.assertFalse(runner['evidence'](root, row))
            db.close()


if __name__ == '__main__':
    unittest.main()
