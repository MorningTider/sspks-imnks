"""Bounded OpenAPI inspection. Keep the shape of a resource, never examples, defaults or a server address."""
from __future__ import annotations

import re

from sspks.acceptance.sspks_accept_plan import IDENTIFIER, SENSITIVE, parse, require

# The only generated input is a 24-character random value from the isolated runtime.
LABELS = ("name", "title", "label", "text", "description", "message", "content", "value",
          "subject", "summary", "body", "caption", "note", "memo")
ROUTE = re.compile(r"(?:/[a-zA-Z0-9_-]{1,39}){1,8}")
MUTATING = re.compile(r"admin|auth|login|logout|passwd|password|signup|register|account|users?|"
                      r"delete|reset|purge|install|migrate|import|exec|command|script|shell|webhook|"
                      r"payment|billing|transfer|send|invite|notify|shutdown|restart|backup|restore", re.I)
LOCAL_REF = re.compile(r"#/(?:components/)?(?:schemas|definitions|responses|requestBodies|parameters)/[A-Za-z0-9_.-]{1,100}")
PARAMETER = re.compile(r"(.+)/\{([A-Za-z_][A-Za-z0-9_]*)\}")
SHAPE = re.compile(r"(200|201) ([a-z]+(?:,[a-z]+){0,3}) ([A-Za-z0-9_.]{1,128}) ([A-Za-z0-9_.]{1,128})")
UNIONS = {"allOf", "anyOf", "oneOf", "not", "if", "then", "else", "dependentRequired",
          "dependentSchemas", "patternProperties", "$dynamicRef", "discriminator"}


def _literal(value):
    if value.startswith('"'):
        return parse(value)
    if value.startswith("'"):
        require(value.endswith("'") and "'" not in value[1:-1])
        return value[1:-1]
    require(value and value[0] not in "&*!|>%" and not value.startswith("<<"))
    if value in ("true", "false", "null") or re.fullmatch("[0-9]{1,9}", value):
        return parse(value)
    return value


def _inline(text, depth=0):
    """Small YAML flow collections with no anchors, tags, multi-line strings or implicit dates."""
    require(depth <= 20)
    if not text.startswith(("[", "{")):
        return _literal(text)
    is_map = text.startswith("{")
    require(text.endswith("}" if is_map else "]"))
    inner = text[1:-1].strip()
    if not inner:
        return {} if is_map else []
    parts, start, level = [], 0, 0
    for i, ch in enumerate(inner):
        if ch in "[{":
            level += 1
        elif ch in "]}":
            level -= 1
            require(level >= 0)
        elif ch == "," and level == 0:
            parts.append(inner[start:i].strip())
            start = i + 1
    require(level == 0)
    parts.append(inner[start:].strip())
    if not is_map:
        return [_inline(part, depth + 1) for part in parts]
    result = {}
    for part in parts:
        raw, sep, value = part.partition(":")
        key = _key(raw)
        require(sep and key not in result)
        result[key] = _inline(value.strip(), depth + 1)
    return result


def _key(raw):
    key = raw.strip().strip("'\"")
    require(re.fullmatch(r"[A-Za-z0-9_/{}.$*-]{1,256}", key) and raw.strip() in (key, "'" + key + "'", '"' + key + '"'))
    return key


def _yaml(text):
    """Read plain block mappings and sequences using only the Worker standard library."""
    rows = []
    for raw in text.splitlines():
        content = raw.strip()
        if not content or content.startswith("#") or (not rows and content == "---"):
            continue
        require("\t" not in raw and len(raw) <= 4096 and len(rows) < 16000)
        indent = len(raw) - len(raw.lstrip())
        # Reject ambiguous comments in quotes rather than interpreting a different value.
        if " #" in content:
            content, _, _ = content.partition(" #")
            require(not re.search(r"""['"]""", content))
        if content.startswith("- ") and re.match(r"[-$\w]+:(?:\s|$)", content[2:]):
            rows.append((indent, "-"))
            content, indent = content[2:], indent + 2
        rows.append((indent, content))

    def block(index, depth, indentless=False):
        require(depth <= 24)
        indent = rows[index][0]
        sequence = rows[index][1].split(" ", 1)[0] == "-"
        result = [] if sequence else {}
        while index < len(rows) and rows[index][0] == indent:
            item = rows[index][1]
            if indentless and item != "-" and not item.startswith("- "):
                break
            index += 1
            if sequence:
                require(item == "-" or item.startswith("- "))
                raw = item[1:].strip()
            else:
                name, sep, raw = item.partition(":")
                key = _key(name)
                require(sep and key not in result)
                raw = raw.strip()
            if raw:
                value = _inline(raw)
            elif index < len(rows) and rows[index][0] > indent:
                value, index = block(index, depth + 1)
            elif (not sequence and index < len(rows) and rows[index][0] == indent
                  and rows[index][1].split(" ", 1)[0] == "-"):
                value, index = block(index, depth + 1, indentless=True)
            else:
                value = None
            if sequence:
                result.append(value)
            else:
                result[key] = value
        return result, index

    require(rows and rows[0][0] == 0)
    result, count = block(0, 0)
    require(count == len(rows))
    return result


def document(raw, yaml):
    text = raw.decode("utf-8-sig")
    result = _yaml(text) if yaml and not text.lstrip().startswith("{") else parse(text)
    require(isinstance(result, dict) and isinstance(result.get("paths"), dict))
    return result


def resource_path(path):
    return (len(path) <= 140 and ROUTE.fullmatch(path) and not MUTATING.search(path)
            and not SENSITIVE.search(path) and not re.search(r"[a-fA-F0-9]{20,}", path))


def _resolve(doc, node):
    """Only a local, typed reference to one object. Cycles, overrides and external references are ineligible."""
    for _ in range(8):
        require(isinstance(node, dict))
        if "$ref" not in node:
            require(not UNIONS.intersection(node))
            return node
        ref = node["$ref"]
        require(len(node) == 1 and LOCAL_REF.fullmatch(ref))
        node = doc
        for part in ref[2:].split("/"):
            node = node[part]
    raise ValueError("reference-depth")


def _prefix(doc):
    if doc.get("swagger") == "2.0":
        prefix = doc.get("basePath", "/")
    else:
        require(re.fullmatch(r"3\.[01]\.\d+", doc.get("openapi", "")))
        servers = doc.get("servers", [{"url": "/"}])
        require(isinstance(servers, list) and len(servers) == 1)
        prefix = servers[0]["url"]
    require(prefix == "/" or ROUTE.fullmatch(prefix))
    return prefix.rstrip("/")


def _operation(doc, path, method):
    item = doc["paths"][path]
    op = item[method]
    require(not {"$ref", "servers"}.intersection(item) and not {"$ref", "servers", "callbacks"}.intersection(op))
    require(not op.get("deprecated") and op.get("security", doc.get("security", [])) == [])
    parameters = item.get("parameters", []) + op.get("parameters", [])
    require(isinstance(parameters, list) and len(parameters) <= 24)
    params = [_resolve(doc, x) for x in parameters]
    for p in params:
        require(p["in"] in ("path", "body") or (p["in"] in ("query", "header", "cookie")
                and p.get("required", False) is False))
    codes = [k for k in op["responses"] if re.fullmatch(r"2\d\d|2XX", k)]
    require(len(codes) == 1 and (codes[0] == "200" or (codes[0] == "201" and method == "post")))
    response = _resolve(doc, op["responses"][codes[0]])
    if doc.get("swagger") == "2.0":
        require("application/json" in op.get("produces", doc.get("produces", [])))
        schema = response["schema"]
    else:
        schema = response["content"]["application/json"]["schema"]
    return op, params, codes[0], schema


def _input(doc, op, params):
    require(not any(p["in"] == "path" for p in params))
    if doc.get("swagger") == "2.0":
        require("application/json" in op.get("consumes", doc.get("consumes", [])))
        bodies = [p for p in params if p["in"] == "body"]
        require(len(bodies) == 1)
        schema = bodies[0]["schema"]
    else:
        require(not any(p["in"] == "body" for p in params))
        body = _resolve(doc, op["requestBody"])
        schema = body["content"]["application/json"]["schema"]
    model = _resolve(doc, schema)
    require(model.get("type", "object") == "object" and isinstance(model.get("properties"), dict))
    required = model.get("required", [])
    require(isinstance(required, list) and len(required) <= 64)
    # Ignore mandatory read-only response metadata when the same schema describes input and output.
    mandatory = {name for name in required if not _resolve(doc, model["properties"][name]).get("readOnly")}
    eligible = []
    for name in LABELS:
        if name not in model["properties"] or (mandatory and name not in mandatory):
            continue
        field = _resolve(doc, model["properties"][name])
        if (field.get("type") == "string" and not field.get("readOnly") and not field.get("writeOnly")
                and not {"pattern", "format", "const", "enum", "contentEncoding"}.intersection(field)
                and field.get("minLength", 0) <= 24 <= field.get("maxLength", 24)):
            eligible.append(name)
    require(eligible and not mandatory.difference(eligible) and len(mandatory) <= 4)
    require(model.get("minProperties", 0) <= max(1, len(mandatory)) <= model.get("maxProperties", 4))
    return eligible, bool(mandatory)


def _selector(doc, schema, names, kind, *, prefer_order=False):
    """Match one declared field, either directly or in a single JSON object envelope."""
    model = _resolve(doc, schema)
    require(model.get("type", "object") == "object")
    props = model["properties"]
    require(isinstance(props, dict) and len(props) <= 128)
    matches = []
    for prefix in ("", "data", "result", "item", "record"):
        if prefix and prefix not in props:
            continue
        fields = _resolve(doc, props[prefix]).get("properties", {}) if prefix else props
        require(isinstance(fields, dict))
        for name in set(names).intersection(fields):
            field = _resolve(doc, fields[name])
            if field.get("type") == kind and not field.get("writeOnly"):
                matches.append((prefix + "." if prefix else "") + name)
    if prefer_order:
        for name in names:
            selected = [selector for selector in matches if selector.split(".")[-1] == name]
            if len(selected) == 1:
                return selected[0]
        raise ValueError("no-readable-field")
    require(len(matches) == 1)
    return matches[0]


def _resource(doc, path, endpoint, key):
    post, params, code, created = _operation(doc, path, "post")
    labels, mandatory = _input(doc, post, params)
    read, params, _, fetched = _operation(doc, endpoint, "get")
    ids = [p for p in params if p["in"] == "path"]
    require(len(ids) == 1 and ids[0]["name"] == key and ids[0].get("required") is True
            and "requestBody" not in read and not any(p["in"] == "body" for p in params))
    kind = (ids[0] if doc.get("swagger") == "2.0" else _resolve(doc, ids[0]["schema"]))["type"]
    require(kind in ("string", "integer") and IDENTIFIER.fullmatch(key) and not SENSITIVE.search(key)
            and len(key) < 40 and key not in labels)
    identifier = _selector(doc, created, {"id", key}, kind)
    expected = _selector(doc, fetched, labels, "string", prefer_order=True)
    if not mandatory:
        labels = [expected.split(".")[-1]]
    return f"{code} {','.join(labels)} {identifier} {expected}"


def resources(doc):
    """Pair POST /collection and GET /collection/{key}. Never combine parts of unrelated documents."""
    try:
        prefix = _prefix(doc)
    except (ValueError, TypeError, KeyError):
        return
    pairs = {}
    for path in doc["paths"]:
        match = PARAMETER.fullmatch(path) if len(path) <= 210 else None
        if (match and match[1].startswith("/") and resource_path(prefix + match[1])
                and isinstance(doc["paths"].get(match[1]), dict) and "post" in doc["paths"][match[1]]):
            pairs.setdefault(match[1], []).append((path, match[2]))
    for path, candidates in sorted(pairs.items())[:64]:
        try:
            require(len(candidates) == 1)
            shape = _resource(doc, path, *candidates[0])
        except (TypeError, AttributeError, KeyError, ValueError):
            shape = "unsupported"
        yield path, prefix + path, shape


def resource_scenarios(rows):
    """Build at most four scenarios, leaving space in the 32-step plan for health and AI checks."""
    resources_by_path = {}
    for row in rows:
        if row["kind"] == "resource" and row["source"].startswith("POST "):
            resources_by_path.setdefault(row["source"][5:], set()).add(row["value"])
    count = 0
    for path, shapes in sorted(resources_by_path.items()):
        if len(shapes) != 1 or not resource_path(path):
            continue
        shape = SHAPE.fullmatch(next(iter(shapes)))
        if not shape:
            continue
        code, fields, selector, expected = shape.groups()
        names = fields.split(",")
        if (not set(names).issubset(LABELS) or SENSITIVE.search(selector) or SENSITIVE.search(expected)
                or expected.split(".")[-1] not in names):
            continue
        count += 1
        variable = f"resource{count}"
        steps = [{"id": variable + "_create", "phase": "SEED", "method": "POST", "path": path,
                  "body": {name: "{{sample}}" for name in names}, "status": int(code), "capture": {variable: selector}}]
        for phase in ("VERIFY", "RESTART", "RESTORE"):
            steps.append({"id": variable + "_" + phase.lower(), "phase": phase, "method": "GET",
                          "path": path + "/{{" + variable + "}}", "status": 200, "expect": {expected: "{{sample}}"}})
        yield variable, steps
        if count == 4:
            break


def business_steps(rows):
    return [step for _, steps in resource_scenarios(rows) for step in steps]


def anonymous_groups(rows, checks):
    """Pass private execution metadata only for complete, unmodified anonymous scenarios."""
    return {step["id"]: key for key, steps in resource_scenarios(rows)
            if all(s in checks for s in steps) for step in steps}
