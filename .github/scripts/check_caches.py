#!/usr/bin/env python3
"""Checks that no cache a fork's pull request can restore ever holds the private test kit.

Any workflow run, a fork's pull request included, can restore a cache entry written on the
default branch (and on the branch a pull request targets), and a fork's pull request runs the
fork's own workflow file, so it can ask for any key. A key namespace protects nothing: what must
hold is that no job that has the kit writes a cache that could contain it. So, in every workflow
here and in the bootstrap-forks action:

- an actions/cache step never caches the kit's mavenLocal publication (io/github/drownek), its
  checkout ($RUNNER_TEMP/pcx-forks), the Gradle user home or the whole of ~/.m2;
- a job that bootstraps the forks with the PLUGWRIGHT_KIT_KEY secret decides whether it has the
  kit before setup-gradle runs (a step with id `kit` whose output `kit` is 'true' or 'false'), and
  its setup-gradle step is read-only whenever that output is 'true' (cache-read-only names
  steps.kit.outputs.kit == 'true'), so ~/.gradle, which then holds the kit's instrumented plugin
  jars, is never saved by such a job.

Run it from the repository root: python3 .github/scripts/check_caches.py. --self-test checks
that it refuses the patterns it exists to refuse.
"""
import pathlib
import sys

import yaml

ROOT = pathlib.Path(__file__).resolve().parents[2]
FORBIDDEN_CACHE_PATHS = ("drownek", "plugwright", "pcx-forks", ".gradle", "runner_temp")
KIT_READ_ONLY = "steps.kit.outputs.kit == 'true'"


def uses(step, action):
    return str(step.get("uses", "")).split("@")[0] == action


def cache_problems(where, steps):
    problems = []
    for step in steps:
        if not (uses(step, "actions/cache") or uses(step, "actions/cache/save")):
            continue
        paths = [p.strip() for p in str((step.get("with") or {}).get("path", "")).splitlines() if p.strip()]
        for path in paths:
            low = path.lower()
            bad = [word for word in FORBIDDEN_CACHE_PATHS if word in low]
            if bad or low.rstrip("/") in ("~/.m2", "~/.m2/repository"):
                problems.append(f"{where}: step '{step.get('name')}' caches {path}, which can hold the private test kit")
    return problems


def job_problems(where, job):
    steps = job.get("steps") or []
    problems = cache_problems(where, steps)
    bootstrap = [i for i, s in enumerate(steps) if str(s.get("uses", "")).endswith("/bootstrap-forks")]
    has_key = any("PLUGWRIGHT_KIT_KEY" in str((steps[i].get("with") or {}).get("plugwright-kit-key", ""))
                  for i in bootstrap)
    if not has_key:
        return problems
    kit = [i for i, s in enumerate(steps) if s.get("id") == "kit"]
    gradle = [i for i, s in enumerate(steps) if uses(s, "gradle/actions/setup-gradle")]
    if not kit:
        problems.append(f"{where}: no step with id 'kit' decides whether the job has the test kit")
    for i in gradle:
        options = steps[i].get("with") or {}
        if str(options.get("cache-disabled", "")).lower() == "true":
            continue
        if KIT_READ_ONLY not in str(options.get("cache-read-only", "")):
            problems.append(f"{where}: setup-gradle may save ~/.gradle with the test kit in it "
                            f"(cache-read-only must name {KIT_READ_ONLY})")
        if str(options.get("cache-write-only", "")).lower() not in ("", "false"):
            problems.append(f"{where}: setup-gradle is write-only")
        if kit and i < kit[0]:
            problems.append(f"{where}: setup-gradle runs before the step that decides whether the job has the kit")
    return problems


def check(files):
    problems = []
    for path in files:
        doc = yaml.safe_load(path.read_text())
        rel = path.relative_to(ROOT) if path.is_relative_to(ROOT) else path
        if "runs" in doc:
            problems += cache_problems(str(rel), doc["runs"].get("steps") or [])
        for name, job in (doc.get("jobs") or {}).items():
            problems += job_problems(f"{rel} job {name}", job)
    return problems


def self_test():
    import tempfile
    leaky = {
        "cached kit": """
runs:
  using: composite
  steps:
    - uses: actions/cache@x
      with:
        path: ~/.m2/repository/io/github/drownek
        key: k
""",
        "writable gradle home": """
jobs:
  build:
    steps:
      - id: kit
        run: echo
      - uses: gradle/actions/setup-gradle@x
      - uses: ./.github/actions/bootstrap-forks
        with:
          plugwright-kit-key: ${{ secrets.PLUGWRIGHT_KIT_KEY }}
""",
        "kit decided too late": """
jobs:
  build:
    steps:
      - uses: gradle/actions/setup-gradle@x
        with:
          cache-read-only: ${{ steps.kit.outputs.kit == 'true' }}
      - id: kit
        run: echo
      - uses: ./.github/actions/bootstrap-forks
        with:
          plugwright-kit-key: ${{ secrets.PLUGWRIGHT_KIT_KEY }}
""",
    }
    failed = False
    with tempfile.TemporaryDirectory() as tmp:
        for name, text in leaky.items():
            path = pathlib.Path(tmp, "w.yml")
            path.write_text(text)
            if not check([path]):
                print(f"self-test: '{name}' was not refused")
                failed = True
    return failed


def main():
    if "--self-test" in sys.argv:
        if self_test():
            sys.exit(1)
        print("self-test: every leaky pattern refused")
    files = sorted((ROOT / ".github/workflows").glob("*.y*ml")) + sorted((ROOT / ".github/actions").glob("*/action.y*ml"))
    problems = check(files)
    for problem in problems:
        print(f"::error::{problem}")
    if problems:
        sys.exit(1)
    print(f"caches: no cache of {len(files)} workflow and action files can hold the test kit")


if __name__ == "__main__":
    main()
