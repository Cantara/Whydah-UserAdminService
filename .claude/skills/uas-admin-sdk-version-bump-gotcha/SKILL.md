---
name: uas-admin-sdk-version-bump-gotcha
description: Documents why `whydah.admin.sdk.version` in UAS's pom.xml carries a comment pinning it to 3.1.8+, what broke before that (legal names with apostrophes or diacritics being rejected), and why the fix had to be an SDK bump rather than a direct Whydah-TypeLib pin. Use this when touching `whydah.admin.sdk.version` or any Whydah-Admin-SDK/Whydah-TypeLib coordinate in UAS's pom.xml, when a build fails on the `enforce-logging-sanity` DependencyConvergence rule after a dependency change, or when investigating a user-create/update request rejected with "Illegal user token" for a name containing an apostrophe or diacritic.
---

# Whydah-Admin-SDK version bump gotcha

## The incident

`Whydah-Admin-SDK` 3.1.7 transitively pulls `Whydah-TypeLib` 3.0.15. Up through 3.0.15,
TypeLib's name-validation regex rejected legal names containing an apostrophe (`Mu K'Paw`,
`O'Brien`) or certain diacritics, including the Sami given name `Ánde`. A user-create or
update request carrying such a name is refused outright, with the caller told
`"Illegal user token"` — not a validation warning, a hard create failure. The incident
surfaced in production via **UIB** (Whydah-UserInvolvementBackend), not UAS directly.

Fixed upstream in TypeLib 3.0.16: the name patterns were widened to `\p{L}\p{M}` and an
over-strict second assertion was dropped. `Whydah-Admin-SDK` 3.1.8 is the first SDK version
that brings in TypeLib 3.0.16.

Commit: `ce5b521` — "fix: raise Whydah-Admin-SDK to 3.1.8 so legal names stop being
rejected". UAS was bumped alongside UIB (and STS, and 1881-SSOLoginWebApp) **pre-emptively**
— not because UAS had a reported incident, but because it builds and passes around the same
`net.whydah.sso.user.types.UserIdentity` objects (see `UserIdentityMapper` usage in
`src/main/java/net/whydah/admin/createlogon/SignupService.java` and
`CreateLogonUserController.java`, both on the signup/create-logon path) and would hit the
identical latent bug on any path that validates a name.

## Where it lives in this repo

`pom.xml`, in `<properties>`:

```xml
<!--
    3.1.8 brings Whydah-TypeLib 3.0.16. Everything up to TypeLib 3.0.15,
    which 3.1.7 pulled in, rejects legal names: anything containing an
    apostrophe (Mu K'Paw, O'Brien) and some diacritics, including the
    Sami given name Ánde. Such a customer cannot be provisioned - the
    create is refused and the caller is told "Illegal user token".
    Bumping the SDK rather than pinning TypeLib directly, because the
    enforce-logging-sanity DependencyConvergence rule rejects a pin that
    disagrees with the version the SDK brings in.
-->
<whydah.admin.sdk.version>3.1.8</whydah.admin.sdk.version>
```

This property feeds the single `Whydah-Admin-SDK` dependency declaration further down
`pom.xml` (`net.whydah.sso:Whydah-Admin-SDK:${whydah.admin.sdk.version}`). UAS has **no
direct dependency on `Whydah-TypeLib`** — it only arrives transitively through the SDK — and
there is no `Whydah-TypeLib` entry anywhere in `pom.xml` to edit directly.

## Why you can't just pin Whydah-TypeLib directly

UAS's `maven-enforcer-plugin` execution `enforce-logging-sanity` (same `pom.xml`, inside
`<build><plugins>`) runs `<dependencyConvergence/>` at the `validate` phase with `fail=true`.
If you add a direct `Whydah-TypeLib` dependency at a version that disagrees with whatever
version `Whydah-Admin-SDK` resolves transitively, the build fails convergence before a
single test runs — regardless of which version is "more correct." The only way to move
TypeLib's resolved version is to move the SDK version that brings it in, which is why the
fix (and the comment) lives on `whydah.admin.sdk.version`, not on a TypeLib pin.

The enforcer execution is named `enforce-logging-sanity` for a different, historical reason
(it also bans concrete logging frameworks via `<bannedDependencies>` — see
`uas-*` sibling skills for the logging-version-lockstep convention) but
`<dependencyConvergence/>` applies to *every* dependency in the tree, not just logging — it's
the same rule that bit the TypeLib pin attempt.

## What to check before touching this property

- **Don't downgrade below 3.1.8** without re-reading the comment — a downgrade silently
  reintroduces the apostrophe/diacritic rejection bug.
- **If you need a newer SDK version**, check what TypeLib version it brings in (SDK's own
  `pom.xml`/release notes) and update the comment if the fix-defining version changes, so the
  next person doesn't have to re-derive the history from `git log`.
- **If `enforce-logging-sanity` fails after bumping any Whydah dependency**, suspect a
  convergence conflict between the version you're pushing and what `Whydah-Admin-SDK`
  resolves transitively — this is the same class of failure that forced the SDK-bump
  strategy here, not a new kind of problem.
- **Companion repos to check for the same fix** if you're chasing a report of rejected names:
  UIB (where this was first reported in production), STS, and 1881-SSOLoginWebApp — all were
  bumped in the same historical fix for the same reason (they build the same `UserIdentity`
  type from the same SDK/TypeLib lineage).
