"""Numeric tool constraints. An unknown clause never authorizes an environment."""
from __future__ import annotations

import re

from sspks.build.sspks_script_tools import VERSION


_CLAUSE = re.compile(r"(>=|<=|!=|==|~=|~>|[<>=~^])?[vV]?([0-9]{1,8}(?:\.[0-9]{1,8}){0,3})((?:\.[*xX]){0,3})")
_HYPHEN = re.compile(r"([vV]?[0-9.]+)\s+-\s+([vV]?[0-9.]+)")


def _numbers(value):
    return tuple(map(int, value.split(".")))


def _full(parts):
    return parts + (0,) * (4 - len(parts))


def _compare(actual, clause):
    if clause in ("*", "x", "X"):
        return True
    match = _CLAUSE.fullmatch(clause)
    if not match:
        return None
    op, text, wildcard = match.groups()
    target = _numbers(text)
    if wildcard and (len(target) + wildcard.count(".") > 4 or op not in (None, "=", "==", "!=")):
        return None
    if not op or op == "=" or wildcard:
        # An immutable pin with omitted patch/minor digits covers that release family.
        return (actual[:len(target)] == target) != (op == "!=")
    value, lower = _full(actual), _full(target)
    if op == "==":
        return value == lower
    if op == "!=":
        return value != lower
    if op == ">=":
        return value >= lower
    if op == ">":
        return value > lower
    if op == "<=":
        return value <= lower
    if op == "<":
        return value < lower
    if op == "^":
        pivot = next((index for index, n in enumerate(target) if n), len(target)-1)
    elif op == "~":
        pivot = min(1, len(target)-1)
    else:  # PEP 440 compatible release and Ruby's pessimistic version operator
        if len(target) < 2 and op == "~=":
            return None
        pivot = max(0, len(target)-2)
    upper = _full(target[:pivot] + (target[pivot]+1,))
    return lower <= value < upper


def _range(actual, expression):
    expression = expression.strip()
    if interval := _HYPHEN.fullmatch(expression):
        start, end = (v.lstrip("vV") for v in interval.groups())
        if not VERSION.fullmatch(start) or not VERSION.fullmatch(end):
            return None
        high = _numbers(end)
        # npm's partial upper endpoint 20 - 24 includes every 24.x release.
        return (_full(actual) >= _full(_numbers(start))
                and (_full(actual)[:len(high)] <= high if len(high) < 3 else _full(actual) <= _full(high)))
    expression = re.sub(r"([<>=!~^])\s+(?=[vV]?[0-9])", r"\1", expression)
    results = [_compare(actual, clause) for part in expression.split(",")
               for clause in re.split(r"\s+", part.strip())]
    return None if None in results else all(results)


def satisfies(version, spec):
    if not (isinstance(version, str) and VERSION.fullmatch(version)
            and isinstance(spec, str) and 0 < len(spec) <= 160):
        return False
    results = [_range(_numbers(version), alternative) for alternative in spec.split("||")]
    return None not in results and any(results)


def matches(version, specs):
    return bool(isinstance(version, str) and VERSION.fullmatch(version)) and all(
        satisfies(version, spec) for spec in specs)
