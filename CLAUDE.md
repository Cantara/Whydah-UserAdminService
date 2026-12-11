# Agent Context

This repository has a `knowledge.yaml` manifest at the root. Read it to understand
structure, relevant documents, and org relationships before exploring code.

Part of the [Cantara](https://wiki.cantara.no) open source ecosystem — federated KCP
knowledge graph. Org manifest: https://wiki.cantara.no/knowledge.yaml

## What this service is

UAS (`UserAdminService`) is the public admin REST façade in front of UIB
(`Whydah-UserIdentityBackend`): it validates application/user tokens via STS, then
proxies/orchestrates CRUD on users, roles, and applications for `UserAdminWebApp` and
Admin-SDK clients. **End-user authentication never comes through here** — that goes
through UIB/STS directly.

## Request flow

client → `SecurityFilter` (token-shape ACL by regex path) → Resource → Service →
`WhydahRoleCheckUtil` (business authorization tier) → `UibXConnection` (HTTP to UIB)
→ UIB.

## Package layout — not typos

`user/` vs `users/`, and `application/` vs `applications/`, are a deliberate
singular-entity/collection split, **not** a duplication bug: singular packages hold
single-resource endpoints, plural packages hold collection endpoints, and each also
has its own `uib/` subpackage of HTTP client classes to UIB. New code must match this
split, not merge it. See skill `uas-dual-package-user-application-split`.

## Entry point

`net.whydah.admin.MainWithJetty` — embedded Jetty + Spring XML context
(`applicationContext.xml`) + Jersey. Context path `/useradminservice`; health at
`/useradminservice/health`.

## Config

Properties load from classpath `useradminservice.properties`, then can be overridden
by `./useradminservice_override.properties` or
`./config/useradminservice_override.properties`. There are **two independent Spring
mechanisms** doing this resolution (the XML `<context:property-placeholder>` vs.
`ApplicationConfig`'s `@PropertySources`), and they have **opposite** override
precedence between those two files on the same run — working directory matters, and
"my override isn't applied" is a recurring real bug. Don't assume first-found-wins or
last-found-wins without checking which consumer you're debugging; see skill
`uas-config-property-precedence` before trusting either file's precedence.

## Build / package

`mvn clean package` (JDK 21). Produces **both** a shaded uber-jar
(`maven-shade-plugin`, `Main-Class: net.whydah.admin.MainWithJetty`) **and** an
appassembler Windows-service (jsw) wrapper from the same main class. Know which
artifact a given deployment target actually uses before changing packaging — see
skill `uas-packaging-shade-vs-appassembler`.

## Dependency hygiene

`maven-enforcer-plugin`'s `enforce-logging-sanity` execution enforces
`dependencyConvergence` — logging (slf4j/logback) and Netty versions are pinned as
single units in `dependencyManagement`. Bumping `whydah.admin.sdk.version` pulls in
`Whydah-TypeLib` transitively and has caused a real regression (apostrophe/diacritic
legal names rejected) — read the version comment block above that property in
`pom.xml` before touching it. See skills `uas-dependency-pinning-and-enforcer` and
`uas-admin-sdk-version-bump-gotcha`.

## Known drift — don't trust blindly

This repo's own `knowledge.yaml` (`version:`, several units' `path:`) and `llms.txt`
(branch name) have each drifted from what `pom.xml` / `gh repo view` actually say.
Verify against those sources rather than assuming the manifest is current — see
skill `uas-knowledge-yaml-drift` for the specifics found in the 2026-12 pass.

## Skills

See `.claude/skills/` for 23 topic-specific skills (auth tiers, the email subsystem,
the UIB connection pattern, test-runner quirks, CI, packaging, config precedence, and
more — also referenced as `type: skill` units in `knowledge.yaml`). Load the relevant
one instead of expecting this file to cover it; this file only covers what's always
true.
