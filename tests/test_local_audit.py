import json
import unittest
from tools import local_audit, rehearse


class LocalAuditTest(unittest.TestCase):
    def test_only_latest_two_fixed_slots_with_numerical_output(self):
        for slot in (1, 2):
            command = local_audit.command(slot)
            self.assertIn("-e readOnlyLatestTwo true", command)
            self.assertIn(f"-e slot {slot}", command)
            self.assertIn("grep -E", command)
        for bad in [True, "1", 0, 3, "1 ; echo"]:
            with self.assertRaises(rehearse.Refused):
                local_audit.command(bad)

    def test_rejects_extra_keys_strings_duplicate_and_impossible_counts(self):
        def validate(row):
            return local_audit.counts("INSTRUMENTATION_STATUS: audit=" + json.dumps(row) +
                                      "\nINSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_CODE: -1\n")
        row = dict(dict.fromkeys(local_audit.FIELDS, 0), present=1, finished=1, ok=1, turns=3)
        self.assertEqual(row, validate(row))
        for bad in [dict(new_tasks="one"), dict(unknown=4), dict(turns=-1), dict(speakers=4),
                    dict(private=1), dict(new_open=2), dict(errors=1), dict(finished=0),
                    dict(new_supported_points=1), dict(invalid=True)]:
            with self.assertRaises(rehearse.Refused):
                validate(dict(row, **bad))
