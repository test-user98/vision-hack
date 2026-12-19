"""Synthetic evaluation fixtures. Nothing here is a device measurement."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from tools.score import score, words


ROOT = Path(__file__).resolve().parents[1]


def fixture(name):
    return json.loads((ROOT / "tests" / "fixtures" / (name + ".json")).read_text(encoding="utf-8"))


class ScoreTest(unittest.TestCase):
    def test_fixture_counts_and_privacy(self):
        result = score(fixture("expected"), fixture("actual"))
        self.assertEqual(result["transcript"]["wordEdits"], 1)
        self.assertEqual(result["speakers"]["accuracy"], 1.0)
        self.assertEqual(result["actions"]["precision"], 0.5)
        self.assertEqual(result["actions"]["recall"], 0.5)
        self.assertEqual(result["decisions"]["recall"], 1.0)
        self.assertEqual(result["citations"], {"facts": 3, "valid": 2, "invalid": 1})
        self.assertEqual(result["timing"]["durationDeltaMs"], -200)
        for content in ["inventory", "Monday", "pilot", "Speaker X"]:
            self.assertNotIn(content, json.dumps(result))

    def test_marks_digits_and_numeric_errors(self):
        self.assertEqual(words("क़ीमत १५, ₹9.50।"), words("क़ीमत 15 9.50"))
        self.assertNotEqual(words("कि"), words("की"))
        self.assertNotEqual(words("१५"), words("50"))
        self.assertNotEqual(words("1.5"), words("15"))

    def test_global_mapping_beats_greedy_and_maps_owners(self):
        def document(speakers, owner):
            return {"turns": [{"id": i, "text": "Yes", "speaker": s} for i, s in enumerate(speakers)],
                    "facts": [{"type": "ACTION", "text": "File", "owner": owner}]}
        # The largest cell is X/A with 3. X/B and Y/A together score 4.
        result = score(document("AAABBAA", "Speaker B"), document("XXXXXYY", "Speaker X"))
        self.assertEqual(result["speakers"]["correctTurns"], 4)
        self.assertEqual(result["actions"]["correct"], 1)

    def test_duplicate_predictions_and_reviewed_open_task(self):
        ref = fixture("expected")
        actual = fixture("expected")
        actual["facts"].append(actual["facts"][0].copy())
        actual["facts"][2]["review"] = True
        result = score(ref, actual)
        self.assertEqual(result["decisions"]["precision"], 0.5)
        self.assertEqual(result["decisions"]["recall"], 1.0)
        self.assertEqual(result["actions"]["correct"], 1)

    def test_full_and_short_speaker_labels_match_anonymous_action_owners(self):
        expected = {"turns": [{"id": 1, "text": "I will file.", "speaker": "Speaker A"}],
                    "facts": [{"type": "ACTION", "text": "File", "owner": "Speaker A"}]}
        self.assertEqual(score(expected, expected)["actions"]["correct"], 1)
        actual = {"turns": [{"id": 1, "text": "I will file.", "speaker": "X"}],
                  "facts": [{"type": "ACTION", "text": "File", "owner": "Speaker X"}]}
        self.assertEqual(score(expected, actual)["actions"]["correct"], 1)
        self.assertEqual(score(actual, expected)["actions"]["correct"], 1)

    def test_gaps_wrong_turn_ids_and_unknown_labels(self):
        ref = {"turns": [{"id": 1, "text": "a b c", "speaker": "A"}], "facts": []}
        hyp = {"turns": [{"id": 2, "text": "one"}], "facts": []}
        result = score(ref, hyp)
        self.assertEqual(result["transcript"]["wordEdits"], 4)
        self.assertEqual(result["speakers"]["correctTurns"], 0)
        self.assertIsNone(result["timing"]["wordCeilingMet"])
        self.assertIsNone(result["decisions"]["precision"])
        self.assertIsNone(score(hyp, ref)["speakers"]["accuracy"])
        hyp["turns"].append(hyp["turns"][0])
        with self.assertRaises(ValueError):
            score(ref, hyp)

    def test_invalid_citations_are_counted_once_per_fact(self):
        doc = fixture("actual")
        for f, citations in zip(doc["facts"], [[1, 1], [True], []]):
            f["evidence"] = citations
        self.assertEqual(score(fixture("expected"), doc)["citations"]["invalid"], 3)

    def test_p95_nearest_rank_and_strict_deadline(self):
        ref = fixture("expected")
        actual = fixture("actual")
        actual.update(notesReadyMs=60000, firstCorrectWordMs=[1500] * 19 + [4000])
        timing = score(ref, actual)["timing"]
        self.assertTrue(timing["wordGoalMet"])
        self.assertFalse(timing["notesDeadlineMet"])
        actual.update(notesReadyMs=59999, firstCorrectWordMs=[3000])
        timing = score(ref, actual)["timing"]
        self.assertTrue(timing["wordCeilingMet"])
        self.assertFalse(timing["wordGoalMet"])
        self.assertTrue(timing["notesDeadlineMet"])
        actual["firstCorrectWordMs"] = [-1]
        with self.assertRaises(ValueError):
            score(ref, actual)

    def test_cli_bad_input_does_not_echo_content_or_traceback(self):
        with tempfile.TemporaryDirectory() as temp:
            bad = Path(temp) / "private.json"
            bad.write_text('{"secret": "private transcript"}', encoding="utf-8")
            proc = subprocess.run([sys.executable, str(ROOT / "tools" / "score.py"), bad, bad],
                                  capture_output=True, text=True)
            self.assertEqual(proc.returncode, 2)
            self.assertEqual(proc.stdout, "")
            self.assertNotIn("private", proc.stderr)
            self.assertNotIn("Traceback", proc.stderr)


if __name__ == "__main__":
    unittest.main()
