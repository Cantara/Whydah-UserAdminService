---
name: uas-knowledge-yaml-drift
description: Documents three concrete drifts in Whydah-UserAdminService's own knowledge.yaml (its version field vs. pom.xml, a user-api unit path that no longer exists, and a kcp_version disagreement with llms.txt — AGENTS.md had the same issue but was fixed in this same pass) found during a 2026-12 scoping pass, and gives a verification checklist. Use this before trusting the current knowledge.yaml as a template, or when asked to "update"/"regenerate"/"fix" this repo's KCP manifest.
---

# knowledge.yaml drift in Whydah-UserAdminService

The manifest at repo root (`knowledge.yaml`) is **not currently accurate**. It was last
touched by commit `520ad83` ("chore: KCP 0.26 — repair manifest YAML, add serving
endpoint binding"), which looked like a cleanup but only fixed *schema* problems
(removed empty `content_hash` stubs, bumped `kcp_version`, added the `serving:`
block). It did not re-derive any *content* field. Don't treat that commit, or the
file as it stands, as a reliable template — verify every field against actual code
before reusing it.

## The three drifts (verified 2026-12-11, against this checkout)

### 1. `version:` is stale against `pom.xml`
`knowledge.yaml` line 17: `version: 2.30.8-SNAPSHOT`
`pom.xml` line 6: `<version>2.31.26-SNAPSHOT</version>`

`git log -p --follow -- pom.xml` shows the Maven version has been bumped release-by-release
many times since (`2.31.23` → `2.31.24` → `2.31.25` → `2.31.26-SNAPSHOT`, via the normal
release-plugin dance). None of the four `knowledge.yaml`-touching commits
(`1bbeb0d`, `49f5bfa`, `18e344e`, `520ad83`) ever touched the `version:` line — it's been
frozen since the manifest was first written.

**Fix**: read `pom.xml`'s top-level `<version>` (the second `<version>` tag in the file,
right after `<artifactId>UserAdminService</artifactId>` — the first `<version>` belongs to
the `<parent>` POM `no.cantara.emi:parent`, don't grab that one by accident).

### 2. `user-api` unit path doesn't exist; the other three units have no path at all
`knowledge.yaml` line 27: `path: src/main/java/net/whydah/useradminservice` — that
package has never existed in this repo. The real package root is `net.whydah.admin`
(matches `groupId net.whydah.identity`, `artifactId UserAdminService` — the manifest
author apparently guessed a package name from the *artifact* name instead of reading
the tree). Actual REST resources live at:

- `src/main/java/net/whydah/admin/user/UserResource.java` — single-user CRUD, plus
  `@Path("/{uid}/roles")` nested inside it for role assignment (line 186)
- `src/main/java/net/whydah/admin/users/UsersResource.java` — multi-user / search
- `src/main/java/net/whydah/admin/useraggregate/UserAggregateResource.java`

The other three units (`application-api`, `role-api`, `integration`) have **no `path`
field at all** in the current manifest — this isn't "one typo to fix," it's "the unit
list was never anchored to the source tree." Before adding paths:

- `application-api` → `src/main/java/net/whydah/admin/application/ApplicationResource.java`
  + `src/main/java/net/whydah/admin/applications/{ApplicationsResource,ApplicationsAdminResource}.java`
- `role-api` → **there is no standalone role controller.** Role/group endpoints are the
  `/{uid}/roles` sub-path inside `UserResource.java` (see above). Don't invent a
  `role/RoleResource.java`-shaped path for this unit — either point it at the same file
  as `user-api` or fold the unit, your call, but verify against the `@Path` annotations
  first (`grep -rn '@Path' src/main/java/net/whydah/admin`), don't guess.
- `integration` ("Whydah STS Integration") → check whether it should actually be UIB
  integration instead/also: `src/main/java/net/whydah/admin/user/uib/UibUserConnection.java`
  and `src/main/java/net/whydah/admin/applications/uib/Command{Get,Find}ApplicationsFromUIB.java`
  exist and are UIB-facing, not STS-facing — the current description may be describing
  the wrong upstream system. Re-verify, don't just add a path to the existing description.

### 3. `kcp_version` disagrees with llms.txt (AGENTS.md has since been fixed)
`knowledge.yaml` line 1: `kcp_version: "0.26"` (bumped `0.21` → `0.26` in `520ad83`).
`llms.txt`: *"This repository ships a **KCP v0.14** manifest"*.

`git log` shows why: `llms.txt` (`f899a2b`) was written **once**, at the original
`v0.14` manifest, and never touched again as `kcp_version` moved
`0.14 → 0.21 (18e344e) → 0.26 (520ad83)`. Same root cause as #1/#2: each "upgrade"
commit only edited `knowledge.yaml` itself.

`AGENTS.md` originally had the identical problem (committed `89ad459`: *"The manifest
follows **KCP v0.14**"*), but this scoping pass rewrote it to stop hardcoding the
version at all — it now points the reader at `knowledge.yaml`'s own `kcp_version`
field instead of citing a number. Don't re-flag `AGENTS.md` for this; `llms.txt` is
the one still carrying the stale literal.

Bonus drift riding along with #3: `llms.txt` links to
`.../Whydah-UserAdminService/main/knowledge.yaml`, but `origin/HEAD` is `master`
(confirm with `git remote show origin` or `git branch -a`), and `knowledge.yaml`'s own
`serving.manifest` / `signing.signature` URLs correctly use `/master/`. The `/main/`
link in `llms.txt` 404s. (`AGENTS.md` no longer carries a raw-manifest link at all, so
this part of the drift doesn't apply to it either.)

## Signing: don't hand-edit `knowledge.yaml.sig`

`.github/workflows/sign-kcp.yml` only fires `on: push: branches: [main, master] paths:
[knowledge.yaml]`, and delegates to the reusable `Cantara/.github/.github/workflows/sign-kcp.yml@main`.
Editing `knowledge.yaml` on a feature branch (as you are, in this worktree) does **not**
re-sign it — `knowledge.yaml.sig` will keep reflecting whatever was last signed on
`master` until your branch merges. Don't try to regenerate or hand-edit the `.sig` file
locally to "match"; it's CI-owned. (Commit `18e344e`'s message carries a `[skip-sign]`
tag — an apparent convention for suppressing a re-sign run — but that logic lives in the
external `Cantara/.github` repo, not here, so treat it as observed, not verified.)

## Checklist for the next regeneration

1. `version:` ← `pom.xml`'s own `<version>` (2nd `<version>` tag, not the `<parent>`'s).
2. Every unit's `path:` ← `grep -rn '@Path' src/main/java/net/whydah/admin` first, then
   assign real files/directories. Zero units should ship without a path.
3. `kcp_version` must match, in the same commit, across `knowledge.yaml`, `AGENTS.md`,
   and `llms.txt` — grep all three for `v0.`/`KCP v`/`KCP SPEC v` before calling it done.
4. Any embedded `raw.githubusercontent.com/.../knowledge.yaml` URL (in any of the three
   files) must use `/master/`, not `/main/`.
5. Leave `knowledge.yaml.sig` alone — it updates itself on merge to `master`/`main`.
