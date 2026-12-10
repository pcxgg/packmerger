#!/usr/bin/env python3
"""Checks that no cache a fork's pull request can restore ever holds the private test kit, and that
no job with the repo.pcx.sh read token can print it.

Any workflow run, a fork's pull request included, can restore a cache entry written on the
default branch (and on the branch a pull request targets), and a fork's pull request runs the
fork's own workflow file, so it can ask for any key. A key namespace protects nothing: what must
hold is that no job that has the kit writes a cache that could contain it.

The kit (plugwright's Gradle plugin, MockBukkit 26.3 and the e2e runner) comes from
repo.pcx.sh/private with the PCX_REPO_TOKEN secret. Gradle keeps what it downloads in ~/.gradle
(caches/modules-2, and the plugin's instrumented jars); the runner's tarball lands in
src/test/e2e/.kit, its contents in node_modules and a copy in npm's cache (~/.npm). So, in every
workflow here and in every local action:

- an actions/cache step never caches any of those: the Gradle user home, the kit's groups
  (io/github/drownek, plugwright), node_modules, .kit, the npm cache, $RUNNER_TEMP, the whole of
  ~/.m2; and actions/setup-node never caches (its `cache` input);
- a job that has the token (a step or the job's or workflow's env refers to secrets.PCX_REPO_TOKEN,
  or the old secrets.PLUGWRIGHT_KIT_KEY) decides whether it has the kit before setup-gradle runs
  (a step with id `kit` whose output `kit` is 'true' or 'false'), and its setup-gradle step is
  read-only whenever that output is 'true' (cache-read-only names
  steps.kit.outputs.kit == 'true'), so ~/.gradle is never saved by such a job;
- such a job never runs Gradle with --info, --debug, -i or -d, nor a shell with set -x (or
  bash -x), and never echoes or printfs the token; Gradle gets it from the environment only.

Run it from the repository root: python3 .github/scripts/check_caches.py. --self-test checks
that it refuses the patterns it exists to refuse.
"""
import pathlib
import re
import sys

import yaml

ROOT = pathlib.Path(__file__).resolve().parents[2]
FORBIDDEN_CACHE_PATHS = ("drownek", "plugwright", "pcx-forks", ".gradle", "runner_temp",
                         "node_modules", ".kit", ".npm", "npm-cache", "_cacache")
KIT_SECRETS = ("secrets.PCX_REPO_TOKEN", "secrets.PLUGWRIGHT_KIT_KEY")
KIT_READ_ONLY = "steps.kit.outputs.kit == 'true'"
VERBOSE_GRADLE = re.compile(r"gradlew?\b[^\n]*\s(--info|--debug|-i|-d)(\s|$)")
SHELL_TRACE = re.compile(r"(^|\n|;|&&)\s*set\s+-[a-wyz]*x|\bbash\s+-[a-wyz]*x\b")
# The value, not the name: $PCX_REPO_TOKEN, ${PCX_REPO_TOKEN}, $ORG_GRADLE_PROJECT_pcxPassword or a
# ${{ secrets.* }} expression on an echo or printf line.
PRINTS_TOKEN = re.compile(r"\b(echo|printf)\b[^\n]*(\$\{?(PCX_REPO_TOKEN|ORG_GRADLE_PROJECT_pcxPassword)\b|\$\{\{\s*secrets\.)")


def uses(step, action):
    return str(step.get("uses", "")).split("@")[0] == action


def cache_problems(where, steps):
    problems = []
    for step in steps:
        if uses(step, "actions/setup-node") and str((step.get("with") or {}).get("cache", "")).strip():
            problems.append(f"{where}: step '{step.get('name')}' has setup-node cache the npm cache, "
                            f"which can hold the private e2e runner")
        if not (uses(step, "actions/cache") or uses(step, "actions/cache/save")):
            continue
        paths = [p.strip() for p in str((step.get("with") or {}).get("path", "")).splitlines() if p.strip()]
        for path in paths:
            low = path.lower()
            bad = [word for word in FORBIDDEN_CACHE_PATHS if word in low]
            if bad or low.rstrip("/") in ("~/.m2", "~/.m2/repository"):
                problems.append(f"{where}: step '{step.get('name')}' caches {path}, which can hold the private test kit")
    return problems


def log_problems(where, steps):
    problems = []
    for step in steps:
        script = str(step.get("run", ""))
        name = step.get("name") or step.get("id") or script.split("\n")[0]
        if VERBOSE_GRADLE.search(script):
            problems.append(f"{where}: step '{name}' runs Gradle with --info or --debug in a job with the token")
        if SHELL_TRACE.search(script):
            problems.append(f"{where}: step '{name}' traces its shell (set -x) in a job with the token")
        if PRINTS_TOKEN.search(script):
            problems.append(f"{where}: step '{name}' prints the token")
    return problems


def has_kit(*parts):
    text = "\n".join(yaml.safe_dump(part) for part in parts if part)
    return any(secret in text for secret in KIT_SECRETS)


def job_problems(where, job, workflow_env):
    steps = job.get("steps") or []
    problems = cache_problems(where, steps)
    if not has_kit(workflow_env, job.get("env"), steps):
        return problems
    problems += log_problems(where, steps)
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
            steps = doc["runs"].get("steps") or []
            problems += cache_problems(str(rel), steps)
            # An action that is handed the token is held to the same logging rules.
            if has_kit(doc.get("inputs"), steps) or "PCX_REPO_TOKEN" in yaml.safe_dump(steps):
                problems += log_problems(str(rel), steps)
        for name, job in (doc.get("jobs") or {}).items():
            problems += job_problems(f"{rel} job {name}", job, doc.get("env"))
    return problems


LEAKY = {
    "cached kit": """
runs:
  using: composite
  steps:
    - uses: actions/cache@x
      with:
        path: ~/.m2/repository/io/github/drownek
        key: k
""",
    "cached Gradle module cache": """
jobs:
  build:
    steps:
      - uses: actions/cache@x
        with:
          path: ~/.gradle/caches/modules-2
          key: k
""",
    "cached node_modules": """
jobs:
  build:
    steps:
      - uses: actions/cache@x
        with:
          path: |
            packmerger-plugin/src/test/e2e/node_modules
          key: k
""",
    "cached npm cache": """
jobs:
  build:
    steps:
      - uses: actions/cache/save@x
        with:
          path: ~/.npm
          key: k
""",
    "setup-node cache": """
jobs:
  build:
    steps:
      - uses: actions/setup-node@x
        with:
          node-version: 22
          cache: npm
""",
    "writable gradle home": """
jobs:
  build:
    steps:
      - id: kit
        run: echo
      - uses: gradle/actions/setup-gradle@x
      - run: ./gradlew build
        env:
          PCX_REPO_TOKEN: ${{ secrets.PCX_REPO_TOKEN }}
""",
    "token in the workflow's env": """
env:
  PCX_REPO_TOKEN: ${{ secrets.PCX_REPO_TOKEN }}
jobs:
  build:
    steps:
      - id: kit
        run: echo
      - uses: gradle/actions/setup-gradle@x
        with:
          cache-read-only: false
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
        env:
          PCX_REPO_TOKEN: ${{ secrets.PCX_REPO_TOKEN }}
""",
    "Gradle with --info": """
jobs:
  build:
    env:
      PCX_REPO_TOKEN: ${{ secrets.PCX_REPO_TOKEN }}
    steps:
      - id: kit
        run: echo
      - uses: gradle/actions/setup-gradle@x
        with:
          cache-read-only: ${{ steps.kit.outputs.kit == 'true' }}
      - run: ./gradlew build --info
""",
    "set -x": """
jobs:
  build:
    steps:
      - id: kit
        run: echo
      - run: |
          set -eux
          ./gradlew build
        env:
          PCX_REPO_TOKEN: ${{ secrets.PCX_REPO_TOKEN }}
""",
    "echoed token": """
jobs:
  build:
    steps:
      - id: kit
        run: echo "token $PCX_REPO_TOKEN"
        env:
          PCX_REPO_TOKEN: ${{ secrets.PCX_REPO_TOKEN }}
""",
}


def self_test():
    import tempfile
    failed = False
    with tempfile.TemporaryDirectory() as tmp:
        for name, text in LEAKY.items():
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
        print(f"self-test: every leaky pattern refused ({len(LEAKY)})")
    files = (sorted((ROOT / ".github/workflows").glob("*.y*ml"))
             + sorted((ROOT / ".github/actions").glob("*/action.y*ml")))
    problems = check(files)
    for problem in problems:
        print(f"::error::{problem}")
    if problems:
        sys.exit(1)
    print(f"caches: no cache of {len(files)} workflow and action files can hold the test kit, "
          f"and no job with the token can print it")


if __name__ == "__main__":
    main()
