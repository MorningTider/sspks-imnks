"""Previous release data used only by tests that exercise the upgrade path."""
from pathlib import Path
from unittest.mock import patch

from sspks.acceptance import sspks_app_probe as probe
from sspks.config import registry
from sspks.upgrade import sspks_upgrade_contract as gate

PREVIOUS = Path(__file__).resolve().parent / "fixtures/legacy"
CONTRACTS, GROUPS = registry.baseline(PREVIOUS)
EXTENSIONS = probe.extensions(GROUPS)
MIGRATIONS = GROUPS["migrations"]


def install(test):
    for target, name, value in ((registry, "BUNDLED", PREVIOUS), (probe, "CONFIGURATION", GROUPS),
                                (probe, "EXTENSIONS", EXTENSIONS), (gate, "MIGRATIONS", MIGRATIONS)):
        change = patch.object(target, name, value)
        change.start()
        test.addCleanup(change.stop)
