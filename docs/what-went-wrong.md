# What went wrong

Mistakes made while working on this fork, oldest first. Each entry says what happened, what it caused, how
it was caught, how it was fixed, and what prevents it. A mistake gets its entry on the day it is found
(tracked in avidrucker/cross-repo-experiments#8).

To add one, copy the template at the end and give it the next number.

## WWG-1: The first mutation run tested nothing (2026-12-19)

- **What happened:** the mutation workflow (PR #4) pinned babashka 1.12.200. That version loaded 0 of the 51
  test namespaces, and `test-bb/run-tests.clj` exits 0 anyway.
- **Effect:** run 50442090253 reported 0 of 1,512 planted bugs caught. Every bug looked like a gap.
- **How it was caught:** 0 caught out of 1,512 was not believable. A debug run (50443963292) showed
  `loaded: 0, skipped: 51, tests: 0`.
- **Fix:** pinned babashka 1.13.232, the version the `tests` workflow gets: 39 namespaces loaded, 264 tests.
- **Prevention:** rule 1 below.

## WWG-2: The first self-check used a bug the suite cannot catch (2026-12-19)

- **What happened:** `script/mutate.edn`'s self-check (a bug the suite must catch before a run starts) first
  replaced `(contains? (::sc/configuration @vwmem) s)` with `false` in `in-final-state?`. The babashka suite
  did not catch it: no test it ran then reached that branch.
- **Effect:** the self-check failed, so the run could not start.
- **How it was caught:** run 50444362628: 264 tests, 0 failures, with the bug planted.
- **Fix:** the self-check became `final-state?` → `(when false`, which the suite catches. The missed bug was
  a real gap: PR #5 later made babashka run the IRP tests, and test570 catches it.
- **Prevention:** none needed. The self-check did its job by refusing to start.

## WWG-3: Four bugs at a time gave different results (2026-12-19)

- **What happened:** the mutation run tested 4 bugs at a time (`-j 4`).
- **Effect:** the two runs of the repeat job disagreed on 2 to 3 bugs, so the survivor list was not
  repeatable.
- **How it was caught:** the repeat job, which exists to compare two runs.
- **Fix:** `-j 2`, two retries for each survivor, and a `:flaky` label for bugs caught only on a retry, which
  are kept out of the baseline. Two separate runs then matched exactly.
- **Prevention:** keep the repeat job.

## WWG-4: Vague statements about what the run had shown (2026-12-19)

- **What happened:** I reported "I had never seen this script catch a bug before this", and "Gap found in
  the fork: no test the babashka suite runs notices…", without saying what was measured or why it mattered.
- **Effect:** the reader had to ask for the evidence, and for what to do about it.
- **How it was caught:** the reader asked.
- **Fix:** rewritten with the run ids, counts and the bug involved. For each missing test, I said concretely
  whether to write it, and why.
- **Prevention:** rule 2 below.

## WWG-5: Adding promesa to babashka changed what babashka tests (2026-12-19)

- **What happened:** to load `irp/runner.cljc` (which needs `promesa.core`) under babashka, PR #5 first added
  promesa to `test-bb/bb-tests.edn`. But `com.fulcrologic.statecharts.promise` uses promesa when it is on the
  classpath, and its own native promises otherwise.
- **Effect:** under babashka the library switched to promesa, so the babashka suite stopped testing the
  native promises it exists to test. `promise_spec` failed 9 assertions.
- **How it was caught:** the 9 failures, then reading the namespace doc of `promise.cljc`.
- **Fix:** promesa was removed. The runner uses the library's promise namespace on CLJ instead.
- **Prevention:** rule 3 below.

## WWG-6: A promesa version that was never published (2026-12-19)

- **What happened:** promesa 12.1.0 was pinned because it loaded under babashka from its GitHub tag. It is
  tagged but not published to Clojars.
- **Effect:** CI could not resolve the dependency.
- **How it was caught:** the CI error, then the tag's README, which gives 12.0.1.
- **Fix:** 12.0.1. Then promesa was removed altogether (WWG-5).
- **Prevention:** rule 3 below.

## WWG-7: A claim about how PR #5 would be merged (2026-12-19)

- **What happened:** I said PR #5's temporary commits (a planted bug and its revert) would disappear in a
  squash merge. It was merged with a merge commit.
- **Effect:** both commits are in `main`'s history. They cancel out, so the code is unaffected.
- **How it was caught:** `git log 5533a72..origin/main` on 2026-12-23.
- **Fix:** none possible without rewriting `main`. Later PRs with temporary commits say "squash-merge" in
  their description.
- **Prevention:** rule 4 below.

## WWG-8: A before/after timing compared the new code with itself (2026-12-23)

- **What happened:** to time the IRP runner before and after the virtual clock (PR #7), I stashed the
  uncommitted change, checked out `main`, and popped the stash. That put the change on `main`'s copy as well.
- **Effect:** both "before" and "after" ran the new runner, so the comparison was invalid.
- **How it was caught:** I noticed the order of git commands before reporting the numbers.
- **Fix:** committed the change, then measured each commit from a clean `git archive` export: 27.8 s before,
  0.6 s after.
- **Prevention:** rule 5 below.

## WWG-9: Where the babashka time went was assumed, not measured (2026-12-23)

- **What happened:** I said the babashka suite's extra time came from IRP tests waiting on real timers,
  before measuring it.
- **Effect:** partly wrong. Timers explained most of the IRP time, but `scxml-conformance-spec` (12 s) is CPU
  time, from loops of 1,000 and 1,200 microsteps run by the interpreter.
- **How it was caught:** the per-namespace times from the CI log's timestamps.
- **Fix:** I reported the measured times and corrected the claim.
- **Prevention:** rule 2 below.

## WWG-10: A substitution that did not match (2026-12-19)

- **What happened:** a `sed` meant to change the promesa version in `test-bb/bb-tests.edn` used single
  spaces, but the file aligns its columns with several.
- **Effect:** the commit was made without the change.
- **How it was caught:** `git commit` reported nothing to commit.
- **Fix:** a pattern that allows any number of spaces.
- **Prevention:** check the diff before committing.

## Rules these entries suggest

1. **A test run that runs nothing must fail.** Check the number of namespaces loaded and tests run, not only
   the exit code. A mutation run where nothing is caught means the run is broken. (WWG-1)
2. **Measure before stating, and say what was measured.** Give the run, the counts and what follows from
   them. Where something is not measured yet, label it an estimate or a hypothesis. (WWG-4, WWG-9)
3. **Before adding or pinning a dependency, check that it is published, and what it changes in the code
   under test**, such as which implementation a library picks when the dependency is present. (WWG-5,
   WWG-6)
4. **Check the merge method before saying what history will look like**, and say in the PR description which
   method it needs. (WWG-7)
5. **Compare two versions from clean copies of two commits** (`git archive` or `git worktree`), never by
   switching branches in a working tree with uncommitted changes. (WWG-8)

## Template

```
## WWG-N: <what went wrong, in a few words> (<date>)

- **What happened:**
- **Effect:**
- **How it was caught:**
- **Fix:**
- **Prevention:** <a rule above, a new rule, or why none is needed>
```
