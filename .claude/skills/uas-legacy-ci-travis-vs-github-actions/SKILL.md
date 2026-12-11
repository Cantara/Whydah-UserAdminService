---
name: uas-legacy-ci-travis-vs-github-actions
description: Explains which CI config in Whydah-UserAdminService is actually live (GitHub Actions sign-kcp.yml + Renovate, plus the external Jenkins build the README badge points at) versus dead (.travis.yml, untouched since 2019 and incompatible with the repo's current Java 21 build). Use this when asked to touch, fix, "modernize", or add to this repo's CI/build pipeline, or when build failures are reported and the instinct is to look at .travis.yml.
---

# Legacy Travis config vs. the real CI in UserAdminService

This repo has **three** CI-shaped things in it, and only two of them do anything.
Before touching CI here, know which is which — it's easy to "fix" the dead one.

## What's actually live

1. **`.github/workflows/sign-kcp.yml`** — the only GitHub Actions workflow in the repo.
   ```yaml
   on:
     push:
       branches: [main, master]
       paths: [knowledge.yaml]
   jobs:
     sign:
       uses: Cantara/.github/.github/workflows/sign-kcp.yml@main
       secrets: inherit
   ```
   It does **not** build or test the project. It only re-signs `knowledge.yaml` (the
   KCP manifest, see `knowledge.yaml.sig`) via a centralized reusable workflow in the
   `Cantara/.github` repo, and only fires when `knowledge.yaml` itself changes on
   `main`/`master`. If you edit `knowledge.yaml`'s content, run
   `kcp sign --update-hashes` (or trigger this workflow) — don't hand-edit the `.sig`
   file or assume a push alone re-signs it outside this workflow path.

2. **`renovate.json`** — extends `local>cantara/Cantara-Renovate-Config`, i.e. this repo
   inherits Cantara's shared Renovate ruleset rather than defining its own. Dependency
   PRs you see against this repo come from that shared config, not from anything local
   to tune here.

3. **The README build badge** points at `https://jenkins.cantara.no/buildStatus/icon?job=Whydah-UserAdminService`
   — i.e. the actual build/test pipeline (whatever runs `mvn clean package` / tests on
   every push) is **external Jenkins**, not GitHub Actions. There is no build-and-test
   GitHub Actions workflow in this repo at all. If someone asks "does CI run the tests
   here", the answer routes to Jenkins, not `.github/workflows/`.

## What's dead: `.travis.yml`

Root-level `.travis.yml` was last touched **2019-04-08** (`git log --follow -- .travis.yml`
shows only trivial "test" commits from that date, nothing since). It is vestigial:

- `addons.apt.packages: [zulu-8]` + `JAVA_HOME=/usr/lib/jvm/zulu-8-amd64` — targets
  **JDK 8**. The current `pom.xml` sets
  `<maven.compiler.release>21</maven.compiler.release>` (and source/target 21) — a
  JDK 8 toolchain cannot compile this codebase as it stands today. The file would not
  pass if it ran.
- `dist: trusty` — Travis's Ubuntu 14.04 image, deprecated for years.
- `script: mvn clean package -Dcheckstyle.skip=true` — references a checkstyle step;
  the current `pom.xml` has no checkstyle plugin configured at all, so that flag is
  also stale.
- There is no evidence of a live Travis CI integration anywhere else in the repo
  (no `.travis` badge in `README.md` — the only CI badge there is the Jenkins one
  above). A prior GitHub Actions attempt at manifest signing
  (`sign-manifests.yml`, added 2026-06-20) was itself later deleted
  (2026-07-14, `chore(ci): remove broken sign-manifests.yml (pre-rotation, missing...`)
  and replaced by today's `sign-kcp.yml` — i.e. this repo has already cleaned up one
  broken CI file; `.travis.yml` is the one still-vestigial file left to decide on.

## What this means for an agent

- **Don't "fix" `.travis.yml`** (e.g. bumping it to a newer JDK) thinking that restores
  CI coverage — it isn't wired to anything live, and spending effort reconciling its
  JDK 8 assumptions with Java 21 is wasted unless a human has confirmed Travis is still
  connected in Travis's own dashboard (which this repo's files can't tell you).
- **Don't treat its absence from GitHub Actions as a gap to fill.** The build/test gap,
  if there is one, is on the Jenkins side, not something to backfill with a new GitHub
  Actions workflow — this repo deliberately only uses Actions for KCP manifest signing.
- If asked to remove it outright, that's a reasonable, low-risk cleanup (one static
  file, no workflow references it) — but confirm with the user first rather than
  assuming based on this file alone that Travis is fully disconnected org-wide.
- If a build/test failure is reported for this repo, look at Jenkins
  (`jenkins.cantara.no/buildStatus/icon?job=Whydah-UserAdminService` and its linked
  job) and at Renovate PRs, not at `.travis.yml` or `sign-kcp.yml`.
