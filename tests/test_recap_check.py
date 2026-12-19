import unittest

from tools.recap_check import passed, videos_passed


class RecapCheckTest(unittest.TestCase):
    def test_two_checks_require_both_tasks_and_a_supported_summary(self):
        row = dict(ok=1, tasks=2, checked=2, prep=1, submission=1, outcome_summary=1, points=0,
                   review=0, errors=0, elapsed_ms=4200)
        self.assertTrue(passed(row))
        self.assertTrue(passed(dict(row, points=1, outcome_summary=0)))
        for difference in [dict(ok=0), dict(submission=0), dict(prep=0), dict(checked=1), dict(tasks=3),
                           dict(errors=1), dict(outcome_summary=0), dict(points=1), dict(review=-1),
                           dict(elapsed_ms=0), dict(extra=1), dict(tasks=True)]:
            self.assertFalse(passed(dict(row, **difference)))

    def test_missing_object_must_be_flagged_and_still_preserve_time(self):
        row = dict(ok=1, tasks=2, checked=1, prep=1, submission=1, outcome_summary=1, points=0,
                   review=1, errors=0, elapsed_ms=4200)
        self.assertTrue(passed(row, brief=True))
        self.assertFalse(passed(dict(row, review=0), brief=True))
        self.assertFalse(passed(dict(row, checked=2), brief=True))
        self.assertFalse(passed(dict(row, submission=0), brief=True))

    def test_demo_requires_a_real_summary_a_decision_and_one_dated_open_task(self):
        row = dict(ok=1, ambiguous=0, summary_only=0, facts=3, valid_refs=3, points=1, topic_hits=1,
                   summary_hits=1, decision_hit=1, dropped_hits=0, tasks=1, task_hit=1, open=1, time_hit=1,
                   review=0, quantity_errors=0, summary_retries=1, fallbacks=0, errors=0, elapsed_ms=6200)
        self.assertTrue(videos_passed(row))
        for field in row.keys() - {"elapsed_ms", "summary_retries", "fallbacks"}:
            self.assertFalse(videos_passed(dict(row, **{field: 1-row[field]})), field)
        self.assertFalse(videos_passed(dict(row, additional=1)))
        self.assertFalse(videos_passed(dict(row, ok=True)))
        self.assertFalse(videos_passed(dict(row, points=2, facts=4, valid_refs=4)))
        unclear = dict(row, ambiguous=1, review=1)
        self.assertTrue(videos_passed(unclear, ambiguous=True))
        self.assertFalse(videos_passed(dict(unclear, review=0), ambiguous=True))
        self.assertFalse(videos_passed(dict(unclear, quantity_errors=1), ambiguous=True))
        saved = dict(row, summary_only=1, facts=1, valid_refs=1, decision_hit=0, tasks=0, task_hit=0,
                     open=0, time_hit=0)
        self.assertTrue(videos_passed(saved, summary_only=True))
        self.assertFalse(videos_passed(dict(saved, tasks=1), summary_only=True))
        self.assertFalse(videos_passed(saved))
