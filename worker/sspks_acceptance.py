#!/usr/bin/env python3
"""Stable command-line entry for packaged and source deployments."""
import sys
from pathlib import Path

# Python isolated mode omits the entry point directory from the import path.
if sys.flags.isolated or getattr(sys.flags, "safe_path", False):
    sys.path.insert(0, str(Path(__file__).resolve().parent))

from sspks.acceptance.runner import main


if __name__ == "__main__":
    raise SystemExit(main())
