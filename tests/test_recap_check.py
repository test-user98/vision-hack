import unittest

from tools.recap_check import passed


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
