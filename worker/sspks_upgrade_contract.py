#!/usr/bin/env python3
"""Check the installed Worker and service contracts before activation."""
import sys
from pathlib import Path

# Python isolated mode omits the entry point directory from the import path.
if sys.flags.isolated or getattr(sys.flags, "safe_path", False):
    sys.path.insert(0, str(Path(__file__).resolve().parent))

from sspks.upgrade.sspks_upgrade_contract import check_runtime


if __name__ == "__main__":
    check_runtime()
