---
name: uas-sentinel-autofix-changelog-convention
description: Explains that CHANGELOG.md entries in this repo are written by an automated "Sentinel auto-fix" pipeline from ephemeral issue-retry files, not by humans doing release notes — use this when reading CHANGELOG.md, git log, or git blame to understand a past change, decide whether an entry/commit represents a reviewed human decision, or investigate why a "retry-*.txt" source file referenced in history can't be found in the working tree.
---

# Sentinel auto-fix changelog convention

`CHANGELOG.md` in this repo is not a hand-maintained release log. Its entries are
written by an automated pipeline ("Sentinel") that detects a production error,
generates a fix, commits it, and appends a changelog entry — all without human
authorship of the prose. Don't read these entries the way you'd read a normal
"Added X / Fixed Y" changelog; they're machine-generated audit trail for one
specific incident-driven autofix.

## What a Sentinel entry looks like

As of this writing, `CHANGELOG.md` has exactly one entry:

```
## [51ebdecf] Sentinel auto-fix
- Source: issues/retry-f5091844-091821.txt
- Error: Add Slack notification when MsGraphMailSender fails to send an email in Whydah-UserAdminService.
- Fingerprint: `d59ac8401752eea2`
```

This was added by commit `c1505eb` ("fix(sentinel): Add Slack notification when
MsGraphMailSender fails to send [auto]", 2026-04-28, author `huy
<misterhuydo@gmail.com>`). The commit message itself carries the same two
machine-written trailers:

```
Error fingerprint: d59ac8401752eea2
Source: issues/retry-f5091844-091821.txt
```

## Key things to know before interpreting one of these

- **The `issues/retry-*.txt` source file does not exist in the repo.** It was an
  ephemeral input to the pipeline (the "retry file" that triggered the fix), never
  committed. Don't go looking for `issues/` in the tree or treat its absence as a
  problem — grep `git log --all --diff-filter=A --name-only -- 'issues/'` if you
  need to confirm; it comes back empty.
- **The fingerprint also gets written into the actual code change**, not just the
  changelog, as a removable breadcrumb. In this entry's case,
  `src/main/java/net/whydah/admin/email/msgraph/MsGraphMailSender.java` has:
  ```java
  log.info("sentinel-d59ac840 sentinel-auto-fix [safe to remove after verification]");
  ```
  (note: the fingerprint in the log line, `d59ac840`, is the changelog fingerprint
  `d59ac8401752eea2` truncated to 8 hex chars — same incident, shortened tag). If
  you see a `log.info("sentinel-<hex> ...")` line anywhere, it's a Sentinel
  breadcrumb, not something a developer meant to ship permanently — it's explicitly
  marked safe to remove once the fix is verified in production, so don't treat it
  as intentional logging design when reviewing or refactoring that code.
- **Not every automated commit gets a CHANGELOG entry.** Commit `dc5b0ed` ("Bump
  Whydah-Admin-SDK to 3.1.7 [sentinel-task]") is a different, simpler automation
  (a dependency bump) tagged `[sentinel-task]` rather than `fix(sentinel): ...
  [auto]`, and it touched only `pom.xml` — no CHANGELOG.md entry. So "Sentinel"
  covers at least two distinct automated-commit shapes in this repo's history:
  a changelog-producing incident autofix (`[auto]`, `fix(sentinel):` prefix) and
  a changelog-silent dependency/task bump (`[sentinel-task]`). When grepping
  history for automated changes, search both `[auto]` and `[sentinel-task]`, not
  just one.
- **The commit author field (`huy <misterhuydo@gmail.com>`) is the pipeline's
  service identity, not a human reviewer you can ask about the change.** Don't
  attribute the fix's reasoning or correctness to a person's judgment the way you
  would for a normal authored commit.

## How to use this when investigating

- `git log --oneline --all -- CHANGELOG.md` finds every Sentinel-produced entry
  (currently just the one above). Each corresponds 1:1 with a commit whose subject
  matches `fix(sentinel): ... [auto]`.
- `grep -rn 'sentinel-' src/` finds any still-present breadcrumb log lines; treat a
  hit as a flag that a Sentinel fix in that file hasn't had its breadcrumb cleaned
  up yet, not as a bug to silently "fix" without understanding why it's there.
- If you're asked to summarize "what changed recently" or write release notes,
  don't just concatenate CHANGELOG.md entries — a Sentinel entry describes an
  incident-driven patch, and conflating it with human-planned feature/release notes
  will misrepresent the nature and provenance of the change to a reader.
