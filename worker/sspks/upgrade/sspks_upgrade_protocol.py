"""Native PostgreSQL upgrade protocol shared by the verifier, probe and generated DSM helper.

Keep this module standalone. The helper embeds the same implementation at packaging time.
"""
import re


class NativeUpgrade:
    """Version 1 uses a JSON service configuration, private directory snapshot and JSON receipt."""

    def __init__(self, protection):
        version = protection.get("protocolVersion", 1)
        if type(version) is not int or version != 1:
            raise ValueError("Unsupported native upgrade protocol")
        required = protection["requiredEntries"]
        optional = protection["optionalEntries"]
        entries = required + optional
        self.config = protection.get("configEntry")
        if "configEntry" not in protection and len(required) == 1:
            self.config, = required
        if (self.config not in required or protection["pointer"] not in optional
                or protection["result"] not in optional or protection["pointer"] == protection["result"]
                or len(set(entries)) != len(entries)
                or not all(re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}", key)
                           for key in (*entries, protection["parent"]))):
            raise ValueError("Invalid native upgrade configuration entry")
        self.port = protection.get("portField", "port")
        self.environment = protection.get("environmentField", "environment")
        self.previous_digest = protection.get("previousDigestField", "oldMigrationSha256")
        self.pointer_field = protection["pointerField"].split(".")
        if (self.port == self.environment or self.previous_digest == self.pointer_field[0]
                or not all(re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", field)
                           for field in (self.port, self.environment, self.previous_digest, *self.pointer_field))):
            raise ValueError("Invalid native upgrade field")

    def backup_path(self, guard):
        for field in self.pointer_field:
            guard = guard[field]
        return guard

    @staticmethod
    def accepts(receipt, target, previous_digest, previous_count=None):
        """Check the target and migration counts. In isolation, also require the exact starting count."""
        if not isinstance(receipt, dict) or not isinstance(previous_digest, str) or not re.fullmatch(
                "[a-f0-9]{64}", previous_digest):
            return False
        start, end = receipt.get("previousMigrations"), receipt.get("verifiedMigrations")
        changed = previous_digest != target["applicationMigrationSha256"]
        return (receipt.get("passed") is True and receipt.get("databaseChecked") is True
                and all(receipt.get(key) == value for key, value in target.items() if key != "protection")
                and type(start) is int and type(end) is int and 0 <= start <= end
                and (previous_count is None or start == previous_count)
                and receipt.get("schemaChanged") is changed and receipt.get("migrationsRun") is (start < end)
                and (changed or start == end))
