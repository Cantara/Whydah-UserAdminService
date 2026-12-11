---
name: uas-operational-scripts-legacy-deploy
description: Explains what scripts/create-service.sh, update-service.sh, start-service.sh, and sync_upstream.sh actually do (bare-metal EC2 user/service provisioning from 2017, and a direct-merge-and-push from the old altran upstream fork) and why none of them should be copied as a template for a new deploy path. Use this before running, "fixing", or modeling a new script on anything in UserAdminService's scripts/ directory, or before trusting sync_upstream.sh's merge-and-push flow.
---

# UAS legacy operational scripts

`scripts/` holds four shell scripts, all last touched 2017-08-18 (`create-service.sh`
2017-12-04). They predate any container/CI deploy path and assume a bare-metal or EC2
host with `sudo` and a human at the keyboard. Nothing here is CI-invoked — treat all
four as historical, not as the current deploy mechanism, and don't model new tooling
on their patterns.

## `create-service.sh` — EC2 user + service bootstrap, and a literal file corruption

Usage: `create-service.sh <ServiceName> <com.group.id>`. With sudo, it:

1. `sudo useradd -m $servicename` — creates a Linux user named after the service
   (skips if the user already exists).
2. Writes `su_to_<username>.sh`, a one-line `sudo su - <username>` convenience wrapper.
3. Writes `/home/<username>/start-service.sh` with a **hardcoded**
   `nohup /usr/bin/java -jar /home/<username>/<servicename>.jar` — this is a different,
   simpler script than the repo's own `scripts/start-service.sh` (see below); don't
   confuse the two when reading the generated host's filesystem.
4. Downloads `update-service-template.sh` from
   `https://raw.githubusercontent.com/Cantara/devops/master/scripted_deploy/` (a
   different repo), then `sed`-replaces `{artifact-id}` and `{group-id}` placeholders
   with `$servicename`/`$groupid` and installs it as
   `/home/<username>/update-service.sh`. The actual update logic lives in that
   external `Cantara/devops` template, not in this repo — reading this script alone
   doesn't tell you what the installed `update-service.sh` does.

**The checked-in file itself is corrupted**: lines 1–23 are the script, then line 24
is a literal pasted shell prompt, `[ec2-user@ip-10-30-1-158 ~]$ more create-service.sh`,
followed by the *entire script duplicated again* (lines 25–93). This is exactly what
it looks like — someone pasted a terminal session (running `more` on the file on an
EC2 box) back into the file and committed it. The script still runs fine (bash ignores
the duplicate definitions), but it's strong physical evidence nobody has touched or
reviewed this file since 2017. Don't "clean up" the duplication as a drive-by fix
without calling it out — it's a trust signal about the whole scripts/ directory, not
a cosmetic nit.

## `update-service.sh` — a second, different "update" mechanism

This is **not** what `create-service.sh` installs on the target host (that's the
downloaded `Cantara/devops` template). This repo's own `update-service.sh` is
self-contained: it hardcodes `A=UserAdminService`, resolves either the latest SNAPSHOT
or a pinned release `$V` from `mvnrepo.cantara.no`'s `maven-metadata.xml`, `wget`s the
resolved jar, and repoints a `UserAdminService.jar` symlink at it. If you're asked to
debug "the update script" on a running host, first check which of the two update
scripts is actually installed there (`/home/<user>/update-service.sh`, from the
devops-repo template) vs. this repo's `scripts/update-service.sh` — they resolve
versions differently (templated artifact/group id vs. hardcoded `net.whydah.identity`)
and aren't guaranteed to agree.

## `start-service.sh` — reads config from the caller's environment, not itself

Used by `Cantara/Whydah`'s `dev-quickstart` (per its own comment). It does **not**
set `$Version` or `$env_vars` — it expects the caller to have exported them first.
If `$Version` is the literal string `FROM_SOURCE`, it re-resolves the jar via
`find target/* -name '*.jar' | grep SNAPSHOT | grep -v javadoc | grep -v original | grep -v lib`
(the shaded-jar selection logic is explained in detail in `uas-packaging-shade-vs-appassembler`
— this skill doesn't repeat it); otherwise it falls back to a hardcoded
`UserAdminService.jar` in the current directory. Running this script standalone
without first exporting `Version`/`env_vars` silently falls through to the
`UserAdminService.jar` branch, not an error.

## `sync_upstream.sh` — merges from a dead fork and pushes unreviewed

```bash
git remote add upstream https://github.com/altran/Whydah-UserAdminService.git
git fetch upstream
git merge upstream/master
git push
```

This points at `altran/Whydah-UserAdminService` — an old corporate fork predating the
current `Cantara/Whydah-UserAdminService` org — not at any Cantara remote. It merges
`upstream/master` into whatever branch is currently checked out and pushes directly,
with no branch check, no PR, and no conflict handling beyond whatever `git merge`
does interactively. Given the repo now lives under Cantara and this points at a fork
that has likely diverged or gone stale since 2017, treat this script as dangerous to
run as-is: it can silently merge years-old, unreviewed altran-side history onto
today's `master` and push it. If upstream sync from the altran fork is ever genuinely
needed again, do it as a reviewed PR (fetch + merge into a feature branch), not by
running this script's `git push` step.

## Practical rule

If asked to add a new provisioning/deploy script for UserAdminService, do not copy
the structure of any of these four as a starting point — they encode a 2017 bare-metal
EC2 workflow (manual `sudo useradd`, hand-run `nohup java -jar`, a template fetched
from a sibling repo) that has no relationship to how the service is actually packaged
today. Flag to whoever's asking that `scripts/` looks superseded and confirm what the
*current* deploy path actually is before extending it.
