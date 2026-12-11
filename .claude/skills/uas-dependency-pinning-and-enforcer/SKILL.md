---
name: uas-dependency-pinning-and-enforcer
description: Explains pom.xml's dependencyManagement blocks that single-source logging (slf4j/logback) and Netty versions, and the maven-enforcer-plugin "enforce-logging-sanity" execution (dependencyConvergence + bannedDependencies) that fails the build on any version drift. Use this before bumping a dependency version, adding a new one, or raising a transitive-dependency CVE fix in UserAdminService's pom.xml, or when a Maven build fails with a DependencyConvergence or banned-dependency error.
---

# UAS dependency pinning and the enforcer

`pom.xml` treats whole dependency families as one unit and uses the Maven Enforcer
Plugin to make drift a build failure instead of a runtime surprise. If you're editing
`pom.xml`, read the comments already in the file first — several encode a specific
incident.

## The enforcer execution

```xml
<execution>
    <id>enforce-logging-sanity</id>
    <goals><goal>enforce</goal></goals>
    <phase>validate</phase>
    <configuration>
        <rules>
            <dependencyConvergence />
            <bannedDependencies>
                <excludes>
                    <exclude>log4j:log4j</exclude>
                    <exclude>org.slf4j:slf4j-log4j12</exclude>
                    <exclude>org.slf4j:slf4j-jdk14</exclude>
                    <exclude>org.slf4j:slf4j-simple</exclude>
                    <exclude>org.slf4j:slf4j-nop</exclude>
                </excludes>
            </bannedDependencies>
        </rules>
        <fail>true</fail>
    </configuration>
</execution>
```

It runs in the `validate` phase — before compilation — so a convergence conflict or a
banned concrete logging framework fails fast, not deep into `package`. Despite the id
("enforce-logging-sanity"), `dependencyConvergence` checks **every** dependency in the
tree, not just logging — any two modules pulling different versions of the same
artifact anywhere in the graph will fail the build. The `bannedDependencies` half is
logging-specific: it blocks concrete backends (log4j, slf4j-jdk14/simple/nop) so
everything is forced through the slf4j API + logback.

Run `mvn validate` (or any later phase) locally to see convergence failures before
pushing — it's cheap and fails before the slow parts of the build run.

## dependencyManagement blocks are single-source-of-truth, not just defaults

Three comments in `pom.xml` say this explicitly for logging (line ~94) and Netty
(line ~153); treat it as the pattern for any family added later:

- **Logging** (`<!-- LOGGING - treat as a single unit, never update independently. -->`,
  properties around line 37-43): `slf4j.version` and `logback.version` are separate
  properties but must stay compatible — the comment cites slf4j 2.0.16+ requiring
  logback 1.5.12+ (`setMDCAdapter`). Check
  https://logback.qos.ch/dependencies.html before bumping either one alone.
- **Netty** (around line 153): every `io.netty:*` artifact is pinned to the same
  `4.1.138.Final` individually in `dependencyManagement`, because
  `reactor-netty-http` was pulling `4.1.112.Final` transitively and convergence
  failed until every module was pinned to match. If you add a new Netty artifact
  (e.g. a new `netty-codec-*`), pin it here too — don't rely on just pinning the
  ones already present.
- Other single-pin blocks exist for the same reason (one transitive dependency
  disagreeing with another): GSON (`com.google.code.gson:gson`, slack pulls 2.12.1
  vs Whydah-Java-SDK's 2.13.2), `net.minidev:json-smart` (2.6.0 vs msal4j's 2.5.2),
  `com.thoughtworks.paranamer` (2.5.2 vs 2.8.3), `org.jboss.logging:jboss-logging`
  (weld's 3.5.0.Final vs hibernate-validator's 3.6.1.Final), `net.bytebuddy:byte-buddy`,
  and `com.microsoft.azure:msal4j`. Each comment names which two transitive pulls
  collided — that's the pattern to follow when you hit a new one: find both sides
  with `mvn dependency:tree -Dverbose`, then add a `dependencyManagement` entry
  pinning the winning version, with a comment naming the colliding sources.

## Why a direct pin can itself fail the enforcer

The `whydah.admin.sdk.version` property comment (pom.xml line ~18-27) documents a
real case: UAS needed Whydah-TypeLib 3.0.16 (via Whydah-Admin-SDK 3.1.8) to stop
rejecting legal names with apostrophes/diacritics (`Mu K'Paw`, `O'Brien`, `Ánde`).
The fix was to bump `whydah.admin.sdk.version`, **not** to add a direct
`whydah-typelib` pin in `dependencyManagement` — a direct pin that disagreed with
whatever version the SDK itself declares is exactly the kind of mismatch
`dependencyConvergence` exists to catch. When a transitive dependency needs a
version bump, prefer bumping the artifact that brings it in over pinning the
transitive dependency directly, unless nothing else is pulling it in a conflicting
version.

## Jackson: a three-artifact family, and a real break

`jackson.version` (currently `2.18.9`) drives `jackson-core`, `jackson-databind`,
and `jackson-annotations` together, in both `dependencyManagement` and the plain
`<dependencies>` block (search `jackson.version` — it's one property, several
`<dependency>` entries).

Commit history shows this family doesn't move at the same cadence across its own
artifacts: a bump to `2.21.5` (meant to fix CVE-2026-54512 / CVE-2026-54515) broke
dependency resolution outright, because `jackson-annotations` has no `2.21.x`
release — it lags behind at `2.19.x`. The fix (`0ac1b02`, "pin Jackson to 2.18.9 for
UserAdminService") moved to `2.18.9`, which has all three artifacts published *and*
still carries both CVE fixes. **Before bumping `jackson.version`, confirm all three
artifacts (`jackson-core`, `jackson-databind`, `jackson-annotations`) actually
publish that exact version** — check Maven Central for `jackson-annotations`
specifically, since it's the one that has lagged before.

## Practical checklist for any dependency change here

1. `mvn dependency:tree -Dverbose` to see what's actually colliding, before guessing.
2. If bumping a version shared across a family (logging, Jackson, Netty), confirm
   every artifact in that family publishes the target version.
3. Prefer bumping the artifact that brings in a transitive dependency over adding a
   direct pin for that transitive dependency — a disagreeing direct pin is what
   `dependencyConvergence` flags.
4. Run `mvn validate` (fast — the enforcer execution runs in this phase) before a
   full build to catch convergence/banned-dependency failures early.
5. If you do need a new single-pin block, add a comment naming the two (or more)
   colliding sources, matching the existing style — the next person (or agent)
   hitting a convergence failure greps these comments first.
