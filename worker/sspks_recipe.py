"""Compatibility checks for newly approved recipes, shared by both isolated clients."""

from hashlib import sha256
import re


def contract(text, docker):
    if any(token in text for token in ("<<", "`", "\\\n", "\\\r")):
        return ""
    lines = []
    for line in text.replace("\r\n", "\n").split("\n"):
        if not line.strip(" \t") or re.fullmatch(r"[ \t]*#(?:[ \t]+[^=]*)?", line):
            continue
        if docker:
            line = re.sub(r"^(ARG[ \t]+(?:[A-Z0-9_]+_)?VERSION=)v?[0-9]+(?:\.[0-9]+){1,3}$",
                          r"\g<1>@release", line)
        else:
            line = re.sub(r"^([ \t]+image:[ \t]+[a-z0-9][a-zA-Z0-9_./:-]*:v?[0-9]+\.[0-9]+\.)[0-9]+$",
                          r"\g<1>@patch", line)
        lines.append(line)
    return sha256("\n".join(lines).encode()).hexdigest()


def verify(path, digest, compatible):
    raw = path.read_bytes()
    if sha256(raw).hexdigest() == digest:
        return
    if not compatible or contract(raw.decode("utf-8"), path.name in ("Dockerfile", "Containerfile")) != compatible:
        raise ValueError("Container file changed outside approved version or comment updates. Re-analyze the manifest.")
    print("Accepted a compatible manifest update. SHA-256 " + sha256(raw).hexdigest(), flush=True)
