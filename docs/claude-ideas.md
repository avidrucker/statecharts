# Claude's ideas

Ideas that Claude, the AI assistant, has proposed while working on this repo. Each one names the entries in
`docs/what-went-wrong.md` it came from.

**None of these is a rule.** Claude wrote them without Avi's approval, so nobody follows them as rules,
Claude included. An idea becomes a rule only when Avi approves it; it then moves into the project's rules and
its entry here says where. Avi's decisions are tracked in avidrucker/cross-repo-experiments#8.

To add one, give it the next number and the what-went-wrong entries behind it. Don't reword an existing idea:
if one turns out wrong or ineffective, add a new one and say so to Avi.

## Ideas (proposed, none approved)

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
6. **Keep the repeat job.** (WWG-3)
7. **Check the diff before committing.** (WWG-10)
