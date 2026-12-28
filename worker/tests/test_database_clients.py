"""Optional real-client tests. Provision new empty local PostgreSQL clusters or networkless MySQL containers."""
import os
import secrets
import shlex
import socket
import subprocess
import time
import unittest

from tests.test_database import Hooks, spec_for

ENGINES = os.environ.get("SSPKS_DATABASE_TESTS", "").split(",")


class DatabaseClientTest(Hooks):
    def setUp(self):
        super().setUp()
        self.profiles = self.etc / "sspks-db"
        self.profiles.mkdir(parents=True, mode=0o700)
        self.secret = secrets.token_hex(24)
        self.commands = {}

    def profile(self, engine, which, port):
        path = self.profiles / (which + ".conf")
        section = "sspks" if engine == "POSTGRESQL" else "client"
        path.write_text(f"[{section}]\nhost=127.0.0.1\nport={port}\nuser=dbtest\npassword={self.secret}\n")
        path.chmod(0o600)
        return path

    def local_pg(self, which):
        # Refuse a failed start, never fall back to an existing server.
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            port = listener.getsockname()[1]
        profile = self.profile("POSTGRESQL", which, port)
        directory = str(self.root / which)
        password = self.root / (which + ".init")
        password.write_text(self.secret + "\n")
        password.chmod(0o600)
        subprocess.run(["initdb", "-U", "dbtest", "--pwfile", str(password), "-A", "scram-sha-256",
                        "-D", directory, "-E", "UTF8", "--no-locale"], stdout=subprocess.DEVNULL, check=True)
        subprocess.run(["pg_ctl", "-D", directory, "-l", directory + ".log", "-o",
                        f"-h 127.0.0.1 -p {port} -k ''", "-w", "start"], check=True)
        self.addCleanup(subprocess.run, ["pg_ctl", "-D", directory, "-m", "fast", "stop"], check=True)
        env = dict(os.environ, PGSERVICEFILE=str(profile), PGSERVICE="sspks")
        if which == "origin":
            subprocess.run(["createdb", "--no-password", "demo"], check=True, env=env)
        cmd = ["psql", "-XAt", "-v", "ON_ERROR_STOP=1", "-w", "-d"]
        self.commands[which] = lambda db, sql: subprocess.check_output(cmd + [db, "-c", sql], env=env)

    def local_mysql(self, which, port):
        profile = self.profile("MYSQL", which, port)
        name = "sspks-db-test-" + secrets.token_hex(6)
        subprocess.run(["docker", "run", "--rm", "-d", "--pull=never", "--network=none", "--name", name,
                        "--tmpfs", "/var/lib/mysql", "-e", "MYSQL_ALLOW_EMPTY_PASSWORD=1",
                        "mysql:8.0", "--port=" + str(port)], check=True)
        self.addCleanup(subprocess.run, ["docker", "stop", "-t", "3", name], check=True)
        command = ["docker", "exec", "-i", name]
        client = command + ["mysql", "-uroot", "--batch", "--skip-column-names"]
        for _ in range(90):
            if subprocess.run(client + ["--protocol=TCP", "-h127.0.0.1", "-P", str(port), "-e", "SELECT 1"],
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0:
                break
            time.sleep(1)
        else:
            self.fail("Isolated MySQL did not start")
        subprocess.run(client, input=("CREATE DATABASE demo; CREATE USER 'dbtest'@'%' IDENTIFIED BY '"
                                      + self.secret + "'; GRANT ALL ON *.* TO 'dbtest'@'%';").encode(), check=True)
        subprocess.run(command + ["sh", "-c", "umask 077; cat > /tmp/test.cnf"], input=profile.read_bytes(), check=True)
        self.commands[which] = lambda db, sql: subprocess.check_output(client + [db, "-e", sql])
        # The host has Python, the offline containers have the actual vendor clients.
        # Only remap the absolute name of the temporary credentials file.
        for executable in ("mysql", "mysqldump"):
            wrapper = self.root / executable
            with wrapper.open("a") as script:
                if which == "origin":
                    script.write("#!/bin/sh\nexport HOME=" + shlex.quote(os.environ["HOME"]) + "\n")
                script.write('if [ "$1" = ' + shlex.quote("--defaults-file=" + str(profile)) + ' ]; then\n'
                             'shift\nexec ' + shlex.join(command + [executable]) +
                             ' --defaults-file=/tmp/test.cnf "$@"\nfi\n')
                if which == "isolated":
                    script.write("exit 1\n")
            wrapper.chmod(0o755)
        self.env["PATH"] = str(self.root) + os.pathsep + os.environ["PATH"]

    def exercise(self, engine):
        self.install(spec_for(engine))
        source, isolated = self.commands["origin"], self.commands["isolated"]
        source("demo", "CREATE TABLE records(id INTEGER PRIMARY KEY, title varchar(32));"
                       "INSERT INTO records VALUES(1, 'sensitive')")
        if engine == "MYSQL":
            source("demo", "CREATE TABLE unsupported(id INT) ENGINE=MyISAM")
            self.hook("preupgrade", code=1)
            source("demo", "DROP TABLE unsupported")
        self.hook("preupgrade")
        self.hook("postupgrade")
        item, = self.folder.glob("*.db")
        self.helper("verify-database", "--upgrade")
        source("demo", "UPDATE records SET title=NULL")
        self.helper("verify-database", code=1)
        source("demo", "UPDATE records SET title='changed'")
        self.hook("start-stop-status", "start", code=1)
        self.assertTrue(item.exists())
        target = self.hook("sspks-restore", "--database", item.name)
        self.assertRegex(target, r"^sspks_restore_[0-9a-f]{24}$")
        self.assertEqual(isolated(target, "SELECT title FROM records").strip(), b"sensitive")
        self.assertEqual(source("demo", "SELECT title FROM records").strip(), b"changed")
        source("demo", "UPDATE records SET title='sensitive'")
        self.hook("start-stop-status", "start")
        self.assertFalse(item.exists())

    @unittest.skipUnless("postgresql" in ENGINES, "Opt in to temporary local PostgreSQL clusters")
    def test_postgresql(self):
        for which in ("origin", "isolated"):
            self.local_pg(which)
        self.exercise("POSTGRESQL")

    @unittest.skipUnless("mysql" in ENGINES, "Opt in to disposable networkless MySQL containers")
    def test_mysql(self):
        self.local_mysql("origin", 3306)
        self.local_mysql("isolated", 3307)
        self.exercise("MYSQL")
