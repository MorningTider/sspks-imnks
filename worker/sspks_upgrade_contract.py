#!/usr/bin/env python3
"""Check the installed Worker and service contracts before activation."""
from sspks.upgrade.sspks_upgrade_contract import check_runtime


if __name__ == "__main__":
    check_runtime()
