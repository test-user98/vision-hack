"""Synthetic checks only. Class, method and exception numbers are one-based."""

import json
import re
import shlex

if __package__:
    from . import deploy, rehearse
else:
    import deploy
    import rehearse


CLASSES = ("CaptionTimingTest", "storage.RoomStoreTest", "ui.MinutesAppTest", "ReferenceScoreTest",
           "storage.OverlapMigrationTest", "storage.SavedSummaryStoreTest")
ERRORS = ("IllegalStateException", "NoSuchMethodError", "NoClassDefFoundError", "AssertionError",
          "RuntimeException", "ComposeTimeoutException", "AppNotIdleException", "ActivityNotFoundException",
          "TimeoutException", "IllegalArgumentException", "ClassNotFoundException", "SecurityException",
          "NullPointerException", "NoMatchingViewException", "UnsupportedOperationException",
          "ComposeNotIdleException", "InitializationError", "ActivityNotFoundError", "NoSuchElementException")
NO_COMPOSE = 20
NOT_RESUMED = 21
CAUSES = ("NoSuchMethodException", "NoSuchFieldException", "InvocationTargetException",
          "IllegalAccessException", "ExceptionInInitializerError", "LinkageError", "VerifyError",
          "ClassCastException", "TimeoutCancellationException")
FRAMES = ("InputManagerEventInjectionStrategy", "Interrogator", "InstrumentationActivityInvoker",
          "MonitoringInstrumentation", "ActivityScenario", "AndroidComposeTestRule", "UiControllerImpl",
          "EspressoLink", "TestLooperManagerCompat", "AndroidComposeUiTestEnvironment",
          "MessageQueue", "Espresso", "ComposeRootRegistry", "AndroidJUnit4ClassRunner",
          "Instrumentation", "TestCoroutineScheduler", "InstrumentationRegistry", "ActivityThread")


def command():
    # Only constant codes and short source line numbers leave the handset.
    rules = [r"s/^INSTRUMENTATION_STATUS_CODE: (-?[0-9])$/S\1/p",
             r"s/^INSTRUMENTATION_CODE: (-?[0-9])$/R\1/p"]
    expected = set()
    root = deploy.ROOT / "app/src/androidTest/java/dev/vision/meet"
    for c, name in enumerate(CLASSES, 1):
        path = root / (name.replace(".", "/") + ".kt")
        names = re.findall(r"@Test\s+fun\s+([a-zA-Z0-9_]+)\(", path.read_text(encoding="utf8"))
        cls = ("dev.vision.meet." + name).replace(".", "[.]")
        rules.append(f"s/^INSTRUMENTATION_STATUS: class={cls}$/C{c}/p")
        rules.append(r"s/^[[:space:]]*at .*\(" + path.stem + r"[.]kt:([0-9]{1,4})\)$/L\1/p")
        for m, method in enumerate(names, 1):
            rules.append(f"s/^INSTRUMENTATION_STATUS: test={method}$/M{m}/p")
            expected.add((c, m))
    if len(expected) != 58:
        raise rehearse.Refused("The synthetic suite changed. Verify the expected test list.")
    # Detect two actionable diagnostics before the generic exception rules.
    rules.extend([
        rf"s/^.*No [Cc]ompose hierarchies found.*$/E{NO_COMPOSE}/p",
        r"s/^.*[Aa]ctivity.*(not [Rr][Ee][Ss][Uu][Mm][Ee][Dd]|never becomes requested state.*RESUMED|"
        rf"wasn't resumed).*$/E{NOT_RESUMED}/p",
    ])
    for n, error in [*enumerate(ERRORS, 1), *enumerate(CAUSES, NOT_RESUMED + 1)]:
        rules.append(r"s/^(INSTRUMENTATION_STATUS: stack=|[[:space:]]*Caused by: )"
                     r"([a-zA-Z0-9_$.]+[.])?" + error + f"(:.*)?$/E{n}/p")
    for n, frame in enumerate(FRAMES, 1):
        rules.append(r"s/^[[:space:]]*at [a-zA-Z0-9_$.]+[.]" + frame + r"([$.].*)$/F" + str(n) + "/p")
    classes = ",".join("dev.vision.meet." + name for name in CLASSES)
    runner = f"am instrument -w -r -e class {classes} {rehearse.RUNNER}"
    return runner + " 2>/dev/null | sed -n -E " + shlex.quote("\n".join(rules)) + " 2>/dev/null", expected


def check(phone):
    cmd, expected = command()
    rehearse.idle(phone)
    rows = rehearse.run_test(phone, cmd, 180).splitlines()
    passed = set()
    failures = starts = c = m = error = line = frame = 0
    for row in rows:
        if not re.fullmatch(r"[CMELF][0-9]{1,4}|[SR]-?[0-9]", row):
            raise rehearse.Refused("Invalid synthetic test response.")
        tag, value = row[0], int(row[1:])
        if tag == "C":
            c = value
        elif tag == "M":
            m = value
        elif tag == "E":
            if value in (NO_COMPOSE, NOT_RESUMED) or (
                    1 <= value <= NOT_RESUMED + len(CAUSES) and error not in (NO_COMPOSE, NOT_RESUMED)):
                error = value
        elif tag == "F" and 1 <= value <= len(FRAMES) and not frame:
            frame = value
        elif tag == "L" and not line:
            line = value
        elif tag == "S" and value == 1:
            starts += 1
        elif tag == "S":
            case = (c, m)
            if value == 0 and case in expected and case not in passed:
                passed.add(case)
            else:
                failures += 1
                print(json.dumps(dict(test_class=c, test_method=m, status=value,
                                      error_code=error, test_line=line, frame_code=frame)), flush=True)
            c = m = error = line = frame = 0
    ok = passed == expected and not failures and starts == len(expected) and rows[-1:] == ["R-1"]
    print(json.dumps(dict(synthetic_started=starts, synthetic_passed=len(passed),
                          synthetic_failed=failures, synthetic_ok=int(ok))), flush=True)
    return ok
