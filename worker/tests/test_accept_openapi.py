"""Declarative resource probes are derived from the schema, never a product name, user example or remote URL."""
import json
import unittest
from unittest.mock import patch

from sspks.acceptance import sspks_accept_discovery as discovery
from sspks.acceptance.sspks_accept_openapi import anonymous_groups
from sspks.acceptance.sspks_accept_runtime import Client
from sspks.acceptance import runner as runner


def model(**properties):
    return {"type": "object", "properties": properties}


def json_body(schema):
    return {"content": {"application/json": {"schema": schema}}}


def resource_document():
    label = {"type": "string", "minLength": 3, "maxLength": 24, "example": "private-sample-do-not-copy"}
    text = {"type": "string"}
    identity = {"type": "integer"}
    create = {"requestBody": json_body({"$ref": "#/components/schemas/Input"}),
              "responses": {"201": json_body(model(data=model(id=identity))), "409": {}}}
    read = {"parameters": [{"name": "noteId", "in": "path", "required": True, "schema": identity}],
            "responses": {"200": json_body(model(result=model(title=text))), "404": {}}}
    return {"openapi": "3.0.3", "servers": [{"url": "/api"}], "components": {
        "schemas": {"Input": dict(model(title=label, extra=text), required=["title"])}},
        "paths": {"/notes": {"post": create}, "/notes/{noteId}": {"get": read}}}


NOTE_APP = '''
from http.server import BaseHTTPRequestHandler, HTTPServer
import json, os, sqlite3
from pathlib import Path

db = sqlite3.connect(Path(os.environ["SYNOPKG_PKGVAR"]) / "notes.db")
db.execute("CREATE TABLE IF NOT EXISTS notes(title text not null)")
db.commit()

class Service(BaseHTTPRequestHandler):
    def reply(self, status, data):
        self.send_response(status)
        self.end_headers()
        self.wfile.write(json.dumps(data).encode())

    def do_POST(self):
        assert self.path == "/api/notes"
        title = json.loads(self.rfile.read(int(self.headers["Content-Length"])))["title"]
        assert len(title) == 24
        row = db.execute("INSERT INTO notes VALUES (?)", (title,)).lastrowid
        db.commit()
        self.reply(201, {"data":{"id":row}})

    def do_GET(self):
        assert self.path.startswith("/api/notes/")
        key = int(self.path.split("/")[-1])
        title, = db.execute("SELECT title FROM notes WHERE rowid = ?", (key,)).fetchone()
        self.reply(200, {"result":{"title":title}})

HTTPServer(("127.0.0.1", int(os.environ["PORT"])), Service).serve_forever()
'''


def facts(doc):
    return discovery.collect([("openapi.json", json.dumps(doc).encode())], "source")


class OpenApiTest(unittest.TestCase):
    def test_generated_resources_use_distinct_samples_and_no_cookies(self):
        doc = resource_document()
        doc["paths"].update({k.replace("/notes", "/cards"): v for k, v in doc["paths"].items()})
        rows = facts(doc)
        steps = discovery.propose({"port": 90}, rows)["checks"]
        self.assertEqual({}, anonymous_groups(rows, steps[:3]))
        client = Client(90, anonymous_groups(rows, steps))
        client.cookies.load("session=manual")
        samples = set()
        with patch.object(client, "request") as request:
            for offset in (0, 4):
                create = steps[offset]
                request.return_value = b'{"data":{"id":2}}'
                client.check(create)
                self.assertTrue(request.call_args.kwargs["anonymous"])
                self.assertNotIn("cookie", request.call_args.args[2])
                sample = json.loads(request.call_args.args[3])["title"]
                samples.add(sample)
                request.return_value = json.dumps({"result": {"title": sample}}).encode()
                for read in steps[offset + 1:offset + 4]:
                    client.check(read)
                    self.assertTrue(request.call_args.kwargs["anonymous"])
                    self.assertNotIn("cookie", request.call_args.args[2])
            client.check({"id": "explicit", "path": "/"})
            self.assertEqual("session=manual", request.call_args.args[2]["cookie"])
            self.assertFalse(request.call_args.kwargs["anonymous"])
        self.assertEqual(2, len(samples))
        self.assertNotIn(client.values["sample"], samples)

    def test_captured_id_cannot_echo_sample_into_a_stateless_read(self):
        rows = facts(resource_document())
        steps = discovery.propose({"port": 90}, rows)["checks"]
        client = Client(90, anonymous_groups(rows, steps))
        def stateless(method, path, headers, body, expected, **kwargs):
            if method == "POST":
                return json.dumps({"data": {"id": json.loads(body)["title"]}}).encode()
            return json.dumps({"result": {"title": path.rsplit("/", 1)[-1]}}).encode()
        with patch.object(client, "request", side_effect=stateless) as request:
            client.check(steps[0])
            for read in steps[1:]:
                with self.assertRaises(ValueError):
                    client.check(read)
            self.assertEqual(1, request.call_count)

    def test_openapi_ref_identifiers_envelopes_and_manual_precedence(self):
        rows = facts(resource_document())
        self.assertNotIn("private-sample", json.dumps(rows))
        self.assertNotIn("operation", [row["kind"] for row in rows])
        self.assertNotIn("checks", discovery.propose({}, rows))
        steps = discovery.propose({"port": 8080}, rows)["checks"]
        self.assertEqual(["SEED", "VERIFY", "RESTART", "RESTORE"], [step["phase"] for step in steps])
        self.assertEqual("/api/notes", steps[0]["path"])
        self.assertEqual({"title": "{{sample}}"}, steps[0]["body"])
        self.assertEqual({"resource1": "data.id"}, steps[0]["capture"])
        for step in steps[1:]:
            self.assertEqual("/api/notes/{{resource1}}", step["path"])
            self.assertEqual({"result.title": "{{sample}}"}, step["expect"])
        for explicit in ([], [{"id": "mine", "phase": "SEED", "path": "/my-probe"}]):
            self.assertEqual(explicit, discovery.propose({"port": 8080, "checks": explicit}, rows)["checks"])

    def test_shape_ambiguity_sensitive_routes_and_unsatisfied_input_never_prompt_an_auto_write(self):
        def blocked(doc):
            self.assertNotIn("checks", discovery.propose({"port": 8000}, facts(doc)))
        for path in ("/users", "/admin/invoices", "/auth/tokens", "/commands", "/restore", "/../secret",
                     "/objects?a=b", "//outside", "/mail/send", "/payments", "/upload/{path}"):
            doc = resource_document()
            doc["paths"] = {route.replace("/notes", path): value for route, value in doc["paths"].items()}
            blocked(doc)
        for field in ({"format": "email"}, {"readOnly": True}, {"enum": ["do-not-use"]}, {"pattern": ".*"},
                      {"maxLength": 22}, {"minLength": 30}, {"oneOf": [{}]}, {"writeOnly": True}):
            doc = resource_document()
            doc["components"]["schemas"]["Input"]["properties"]["title"].update(field)
            blocked(doc)
        doc = resource_document()
        doc["paths"]["/notes"]["post"]["parameters"] = [{"in": "query", "name": "q", "required": True}]
        blocked(doc)
        doc = resource_document()
        doc["paths"]["/notes/{noteId}"]["get"]["parameters"][0]["schema"] = {"type": "string"}
        blocked(doc)
        doc = resource_document()
        doc["components"]["schemas"]["Input"]["required"].append("extra")
        blocked(doc)
        doc = resource_document()
        doc["paths"]["/notes/{slug}"] = {}
        blocked(doc)
        doc = resource_document()
        doc["security"] = [{"auth": []}]
        blocked(doc)
        doc = resource_document()
        doc["servers"] = [{"url": "https://example.invalid/api"}]
        blocked(doc)
        for ref in ("https://elsewhere", "file:///local", "#/components/schemas/Input"):
            doc = resource_document()
            doc["components"]["schemas"]["Input"] = {"$ref": ref}
            blocked(doc)

    def test_bounded_automatic_checks_and_conflicting_contracts(self):
        doc = resource_document()
        first = facts(doc)
        doc["paths"]["/notes"]["post"]["responses"] = {"200": json_body(model(id={"type": "integer"}))}
        self.assertNotIn("checks", discovery.propose({"port": 90}, first + facts(doc)))
        paths = doc.pop("paths")
        doc["paths"] = {route.replace("notes", f"samples{i}"): value for i in range(50)
                        for route, value in paths.items()}
        steps = discovery.propose({"port": 90}, facts(doc))["checks"]
        self.assertEqual(len(steps), 16)
        self.assertEqual(len({s["id"] for s in steps}), 16)
        self.assertEqual(len(runner.business_checks(steps)), 16)

    def test_multiple_required_text_fields_and_automatic_reanalysis(self):
        doc = resource_document()
        model = doc["components"]["schemas"]["Input"]
        model["properties"]["body"] = {"type": "string"}
        model["required"].append("body")
        rows = facts(doc)
        plan = discovery.propose({"port": 90}, rows)
        self.assertEqual({"title": "{{sample}}", "body": "{{sample}}"}, plan["checks"][0]["body"])
        self.assertEqual({"result.title": "{{sample}}"}, plan["checks"][1]["expect"])
        model["properties"]["body"]["format"] = "password"
        self.assertNotIn("checks", discovery.propose({"port": 90}, facts(doc)))

    def test_optional_name_absent_from_read_response_uses_shared_title(self):
        doc = resource_document()
        model = doc["components"]["schemas"]["Input"]
        model.pop("required")
        model["properties"]["name"] = {"type": "string"}
        plan = discovery.propose({"port": 90}, facts(doc))
        self.assertEqual({"title": "{{sample}}"}, plan["checks"][0]["body"])

    def test_second_write_echo_is_not_preservation(self):
        steps = discovery.propose({"port": 90}, facts(resource_document()))["checks"]
        for extra in ({"method": "POST", "body": {"echo": "{{sample}}"}}, {"path": "/read?value={{sample}}"},
                      {"headers": {"X-Sample": "{{sample}}"}}):
            self.assertFalse(runner.business_checks([steps[0], dict(steps[1], **extra)]))

    def test_swagger_two_json_identifies_stable_field_and_path_parameter(self):
        doc = {"swagger": "2.0", "basePath": "/v2", "consumes": ["application/json"],
               "produces": ["application/json"], "definitions": {
                    "Item": dict(model(id={"type": "string", "readOnly": True}, name={"type": "string"}),
                                 required=["id", "name"])}}
        definition = {"schema": {"$ref": "#/definitions/Item"}}
        doc["paths"] = {
            "/widgets": {"post": {"parameters": [{"in": "body", **definition}], "responses": {"200": definition}}},
            "/widgets/{id}": {"parameters": [{"in": "path", "name": "id", "type": "string", "required": True}],
                              "get": {"responses": {"200": definition}}}}
        steps = discovery.propose({"port": 90}, facts(doc))["checks"]
        self.assertEqual("/v2/widgets", steps[0]["path"])
        self.assertEqual({"name": "{{sample}}"}, steps[0]["body"])

    def test_restricted_yaml_block_and_flow_collections(self):
        data = b"""
openapi: 3.1.0
paths:
  /cards:
    post:
      requestBody:
        content:
          application/json:
            schema:
              type: object
              required: [label]
              properties:
                label: {type: string}
      responses:
        '201':
          content:
            application/json:
              schema: {$ref: '#/components/schemas/Card'}
  /cards/{id}:
    get:
      parameters:
        - name: id
          in: path
          required: true
          schema: {type: integer}
      responses:
        "200":
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/Card'
components:
  schemas:
    Card:
      type: object
      properties:
        id: {type: integer}
        label: {type: string}
"""
        def plan(raw):
            return discovery.propose({"port": 90}, discovery.collect([("openapi.yaml", raw)], "source"))
        self.assertEqual({"label": "{{sample}}"}, plan(data)["checks"][0]["body"])
        indentless = data.replace(b"required: [label]", b"required:\n              - label")
        self.assertEqual(plan(data), plan(indentless))
        for bad in (data + b"paths: {}\n", data.replace(b"[label]", b"!!type [label]"),
                    data.replace(b"[label]", b"*alias"), data.replace(b"[label]", b"&tag [label]"),
                    data.replace(b"[label]", b"[" * 200 + b"]" * 200)):
            self.assertNotIn("checks", plan(bad))


if __name__ == "__main__":
    unittest.main()
