#!/usr/bin/env python3
"""Stable command-line entry for packaged and source deployments."""
import os
import sys
from pathlib import Path

# Python isolated mode omits the entry point directory from the import path.
if sys.flags.isolated or getattr(sys.flags, "safe_path", False):
    sys.path.insert(0, str(Path(__file__).resolve().parent))

# Only a lease can set parameters on a build Worker. Independent verification tools
# have their own entry points and receive a private file from the platform.
os.environ.pop("SPK_MANAGED_ACCEPTANCE", None)
os.environ.pop("SPK_MANAGED_ACCEPTANCE_SHA256", None)
from sspks.runtime.worker import cli


if __name__ == "__main__":
    raise SystemExit(cli())
