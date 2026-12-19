import json
import unittest
from unittest.mock import Mock, patch

from tools import meeting_path as path, rehearse


class MeetingPathTests(unittest.TestCase):
    def test_slots_are_repeatable_full_duration_and_third_voice_is_late(self):
        pcm = path.render(lambda speaker, text: b"\x01\0" * 16_000)
        self.assertEqual(len(pcm), 180 * 32_000)
        self.assertEqual(sum(pcm), len(path.SCRIPT) * 16_000)
        self.assertEqual(next(sec for sec, voice, _ in path.SCRIPT if voice == "Karen"), 94)
        for sec, _, _ in path.SCRIPT:
            self.assertEqual(pcm[sec * 32_000], 1)
        for invalid in [b"", b"\0" * 16_000, b"\x01" * 500_000]:
            with self.assertRaises(rehearse.Refused):
                path.render(lambda *args: invalid)

    def test_instrumentation_must_show_actual_coverage_and_real_time_budget(self):
        row = dict(dict.fromkeys(path.FIELDS, 1), duration_ms=180000, slots_matched=15, slots_total=15,
                   speakers=3, voices_matched=3, after_stop_ms=34_000, tasks=2, tasks_saved=2, tasks_reopened=2,
                   english=0, failures=0, stale_hits=0, dropped_hits=0, missing_evidence=0, facts_saved=4,
                   facts_reopened=4, facts=4, turns=15, turns_saved=15, turns_reopened=15)
        def evaluate(data):
            return path.score("INSTRUMENTATION_STATUS: metrics=" + json.dumps(data) +
                              "\nINSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_CODE: -1\n", True)
        self.assertEqual(row, evaluate(row))
        for change in [dict(slots_matched=14), dict(stale_hits=1), dict(after_stop_ms=58000),
                       dict(points=0), dict(speakers=2), dict(tasks_reopened=0), dict(time_hit=0),
                       dict(voices_matched=2), dict(report_hit=0), dict(open_hit=0), dict(audio_ok=0),
                       dict(topic_hits=0), dict(reopen_ok=0), dict(late_join_hit=0), dict(unknown=1)]:
            with self.assertRaises(rehearse.Refused):
                evaluate(dict(row, **change))
        self.assertEqual(evaluate(dict(row, ok=0, quality_ok=0, stale_hits=1))["ok"], 0)

    def test_no_cleanup_on_collision_and_scoped_cleanup_on_failure(self):
        phone = Mock()
        def check_file(_phone, _path, stream, size, checksum):
            self.assertGreaterEqual(stream.fileno(), 0)
            self.assertEqual(stream.read(), b"\1\2")
            raise rehearse.Refused("Synthetic interruption")
        with patch.object(path.measure, "check_pair"), patch.object(path.measure, "upload", side_effect=check_file):
            with self.assertRaises(rehearse.Refused):
                path.replay(phone, ("app", "test"), b"\1\2", True)
            cleanup = phone.private.call_args.args[0]
            self.assertEqual(cleanup.count("no_backup/rehearsal/"), 6)
            self.assertNotIn("*", cleanup)
            self.assertNotIn("minutes.db", cleanup)
            phone.reset_mock()
            phone.private.side_effect = [None, rehearse.Refused("collision")]
            with self.assertRaises(rehearse.Refused):
                path.replay(phone, ("app", "test"), b"\1\2", True)
            self.assertEqual(phone.private.call_count, 2)
