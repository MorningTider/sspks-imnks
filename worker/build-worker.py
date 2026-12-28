#!/usr/bin/env python3
"""Stable command-line entry for packaged and source deployments."""
from sspks.runtime.worker import cli


if __name__ == "__main__":
    raise SystemExit(cli())
