#!/usr/bin/env python3
"""Fail when a test suite or test class in the sources is missing from the reports of a finished run.

Gradle reports success when a test task finds nothing to run, and when it finds only some of what is
there: without `junit-vintage-engine`, an Android host task runs its JUnit 6 classes, skips every
TestBalloon suite and still goes green. A module whose tests no job names is just as quiet.

Run it after the tests, from the repository's root:

    scripts/assert-suites-ran.py [--modules NAME[,NAME...] | --all-modules-except NAME[,NAME...]]

Each `<module>/build/test-results/<task>/` is compared with the `val FooTest by testSuite` suites and
the `@Test` classes in the source sets that task compiles. On Android host tests a suite's name is
lost from the report (every suite is listed under TestBalloon's own JUnit 4 class), so there the check
is that the class reported tests.

A task that finds nothing writes no report, so name the modules that the run should have tested:
`--modules` lists them, `--all-modules-except` lists the others. In those, each source set with tests
needs a task that reported.
"""

import argparse
import re
import subprocess
import sys
import xml.etree.ElementTree as ElementTree
from pathlib import Path

ANDROID_SUITES = "de.infix.testBalloon.framework.shared.internal.entryPoint.TestBalloonJUnit4"

# The source sets that `source_sets` knows a task for. Others, such as `iosTest`, are not checked.
CHECKED_SOURCE_SETS = {"commonTest", "androidHostTest", "test", "jvmTest", "desktopTest"}

PACKAGE = re.compile(r"^package\s+([\w.]+)", re.M)
SUITE = re.compile(
    r"^(?:internal |public )?val (\w+)(?:\s*:\s*\w+)?\s+by\s+(?:testSuite|robolectricTestSuite)\b", re.M
)
NESTED = re.compile(r"\btestSuite\(\s*\"([^\"$]+)\"")
CLASS = re.compile(r"^(?:internal |public )?class (\w+)", re.M)
TEST_ANNOTATION = re.compile(r"^\s+@(?:Test|TestFactory|ParameterizedTest)\b", re.M)


def source_sets(task):
    """The test source sets that a unit test task compiles, or None for a task that is not one."""
    if task == "testAndroidHostTest":
        return {"commonTest", "androidHostTest"}
    if task == "test" or re.fullmatch(r"test\w*UnitTest", task):
        return {"test"}
    if task in ("jvmTest", "desktopTest"):
        return {"commonTest", task}
    return None


def tests_in(text):
    """The suites (with the suites nested in them) and the test classes that a source file declares."""
    package = PACKAGE.search(text)
    prefix = package.group(1) + "." if package else ""
    # A suite made of nested suites only is reported by their names alone.
    suites = []
    found = list(SUITE.finditer(text))
    for index, suite in enumerate(found):
        end = found[index + 1].start() if index + 1 < len(found) else len(text)
        suites.append((prefix + suite.group(1), NESTED.findall(text, suite.end(), end)))
    classes = []
    declarations = list(CLASS.finditer(text))
    for index, declaration in enumerate(declarations):
        end = declarations[index + 1].start() if index + 1 < len(declarations) else len(text)
        if TEST_ANNOTATION.search(text, declaration.end(), end):
            classes.append(prefix + declaration.group(1))
    return suites, classes


def sources(root):
    """Maps each module directory to its test source sets, and those to their (suites, classes)."""
    listed = subprocess.run(
        ["git", "-C", root, "ls-files", "-z", "*.kt"], check=True, capture_output=True, text=True
    )
    modules = {}
    for path in filter(None, listed.stdout.split("\0")):
        match = re.match(r"(.+?)/src/(\w*[tT]est)/", path)
        if not match or match.group(2) == "androidTest":
            continue
        suites, classes = tests_in((root / path).read_text(encoding="utf-8"))
        if suites or classes:
            found = modules.setdefault(match.group(1), {}).setdefault(match.group(2), ([], []))
            found[0].extend(suites)
            found[1].extend(classes)
    return modules


def reported_classes(directory):
    """The class name of every test case in a task's reports, without what a runner adds to it."""
    names = set()
    for report in directory.glob("*.xml"):
        for case in ElementTree.parse(report).getroot().iter("testcase"):
            name = re.sub(r"\[.*$", "", case.get("classname", "")).removeprefix("suite_")
            # TestBalloon writes the spaces of a nested suite's name as non-breaking ones.
            names.add(name.replace("\N{NO-BREAK SPACE}", " "))
    return names


def missing_from(declared, reported):
    suites = [suite for source_set in declared for suite in declared[source_set][0]]
    classes = [name for source_set in declared for name in declared[source_set][1]]

    def ran(name):
        return any(it == name or it.startswith((name + ".", name + "$")) for it in reported)

    missing = [name for name in classes if not ran(name)]
    if ANDROID_SUITES not in reported:
        missing += [
            name for name, nested in suites if not ran(name) and reported.isdisjoint(nested)
        ]
    return sorted(missing)


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--root", type=Path, default=Path("."))
    parser.add_argument("--reports", type=Path, help="where the modules' build directories are")
    modules = parser.add_mutually_exclusive_group()
    modules.add_argument("--modules", metavar="NAMES", help="the modules that must have reports")
    modules.add_argument("--all-modules-except", metavar="NAMES")
    options = parser.parse_args()
    reports = options.reports or options.root

    found = sources(options.root)
    required = set()
    if options.modules is not None:
        required = set(options.modules.split(","))
    elif options.all_modules_except is not None:
        required = set(found) - set(options.all_modules_except.split(","))

    failures = [f"{module} has no unit tests in the sources" for module in required - set(found)]
    for module, declared in sorted(found.items()):
        covered = set()
        # What a task of its own ran, such as one that prepares files for a single suite.
        elsewhere = set()
        for directory in (reports / module / "build/test-results").glob("*/"):
            if source_sets(directory.name) is None:
                elsewhere |= reported_classes(directory)
        for directory in sorted((reports / module / "build/test-results").glob("*/")):
            compiled = source_sets(directory.name)
            if compiled is None or not any(directory.glob("*.xml")):
                continue
            covered |= compiled
            in_task = {name: tests for name, tests in declared.items() if name in compiled}
            missing = missing_from(in_task, reported_classes(directory) | elsewhere)
            total = sum(len(suites) + len(classes) for suites, classes in in_task.values())
            print(f"{module}:{directory.name}: {total - len(missing)} of {total} ran")
            failures += [f"{module}:{directory.name} did not run {name}" for name in missing]
        if module not in required:
            continue
        if not covered:
            failures.append(f"{module} has unit tests, but no test task of it ran")
            continue
        for source_set in sorted((declared.keys() & CHECKED_SOURCE_SETS) - covered):
            missing = missing_from({source_set: declared[source_set]}, elsewhere)
            failures += [f"{module} has no report of {source_set}'s {name}" for name in missing]

    if failures:
        print("\nTests in the sources that this run skipped without saying so:", file=sys.stderr)
        print("\n".join(f"  {failure}" for failure in failures), file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
