---
name: uas-packaging-shade-vs-appassembler
description: Explains the two build outputs UserAdminService's pom.xml produces from the same Main-Class (net.whydah.admin.MainWithJetty) — a maven-shade uber-jar and an appassembler-generated Windows-service (jsw) daemon wrapper — and which one the repo's actual deploy scripts consume. Use this when asked to "fix the build", "deploy", or "package" UserAdminService, before touching pom.xml's packaging plugins or picking which target/ artifact to ship.
---

# Shade uber-jar vs appassembler jsw wrapper

`pom.xml`'s `<build><plugins>` runs **three** packaging-related plugins in the
`package` phase, all pointed at the same `Main-Class`,
`net.whydah.admin.MainWithJetty` — but they produce different artifacts for
different deploy paths. Only one of them is what actually ships.

## The three plugins

1. **`maven-jar-plugin`** — builds the normal thin jar and stamps
   `Main-Class: net.whydah.admin.MainWithJetty` into its manifest. This jar has
   no dependencies on its classpath, so it can't be run with `java -jar` on its
   own.
2. **`maven-shade-plugin` (3.6.0)** — bundles that thin jar plus every
   dependency into one fat jar. Because `createDependencyReducedPom` is `false`
   and no shaded classifier is set, the shaded jar **replaces** the main
   artifact at `target/UserAdminService-<version>.jar`, and the original thin
   jar survives alongside it as `target/original-UserAdminService-<version>.jar`.
   Its `ManifestResourceTransformer` re-sets `Main-Class` to `MainWithJetty` on
   the fat jar (needed because the shading process can otherwise clobber the
   manifest).
3. **`appassembler-maven-plugin` (2.1.0)**, `generate-daemons` goal — generates
   a **Windows Service Wrapper (jsw)** daemon under
   `target/jsw/UserAdminService/`, using `repositoryLayout=flat`: every
   dependency is copied there **unshaded**, as individual jars in a `lib/`
   subfolder, and a `.bat`/`.exe` launcher is generated that builds its
   classpath from that `lib/` folder — not from the shaded jar. This is where
   `wrapper.ntservice.name`, `wrapper.console.title` etc. (all set to
   `${service.name}` = `Whydah-UserAdminService`) come from.
   `maven-assembly-plugin` then zips that `target/jsw/UserAdminService/`
   directory (plus `src/main/assembly/config_override` and `dist/config`) per
   `src/main/assembly/assembly.xml` (`id=zip`) into the final `*-zip.zip`.

So one `mvn package` run leaves **both** a runnable shaded jar and a
jsw/Windows-service tree sitting in `target/`, built from the same source,
with the same `Main-Class`, but with completely different classpath layouts.

## Which one the repo actually deploys

Every real deploy path in this repo uses the **shaded jar**, not the jsw zip:

- `scripts/start-service.sh` (used by `Cantara/Whydah`'s `dev-quickstart`)
  resolves the artifact with:
  ```bash
  Version=$(find target/* -name '*.jar' | grep SNAPSHOT | grep -v javadoc | grep -v original | grep -v lib)
  ```
  Each `grep -v` is excluding a specific sibling artifact that also lands
  under `target/`: `javadoc` drops the javadoc jar (`maven-javadoc-plugin`'s
  `attach-javadocs` execution), `original` drops the shade plugin's renamed
  thin jar, and **`lib` drops the appassembler jsw tree's dependency jars**
  (`target/jsw/UserAdminService/lib/*.jar`) — which also match
  `find target/* -name '*.jar'` since they're under the same build directory.
  What's left is exactly the one shaded uber-jar.
- `scripts/create-service.sh` / `scripts/update-service.sh` (EC2 provisioning)
  download `UserAdminService-<version>.jar` straight from Cantara's Nexus
  (`mvnrepo.cantara.no`, releases or snapshots) and run it with plain
  `nohup java -jar ...` — again the single-jar deploy, never the jsw zip.
- `README.md`'s manual install instructions do the same: `wget` the plain
  `net.whydah.identity:UserAdminService` jar from Nexus, then
  `nohup java -jar -DIAM_CONFIG=... $JARFILE &`.

**The jsw/appassembler zip has no consumer in this repo.** It looks like a
legacy Windows-service packaging path (the `jsw` generator is explicitly
restricted to `windows-x86-64`) that nothing here currently installs or runs.

## It may not even build cleanly right now

`src/main/assembly/assembly.xml` references two directories as fileSet
sources — `src/main/assembly/config_override` and `dist/config` — and
`git ls-files` shows **neither exists anywhere in this repo**. If you're
asked to fix or re-enable the appassembler/assembly zip output, check whether
`mvn package` even gets through the `assembly:single` execution first; don't
assume the zip path is a working baseline just because the plugin config
looks complete.

## Practical rule

- "Fix the build" / "why won't it start" for the actual running service →
  the problem is almost certainly in the **shade** config or in
  `MainWithJetty`/its classpath, not in appassembler. Check
  `target/UserAdminService-<version>.jar` (not `original-*`, not anything
  under `target/jsw/`).
- If someone asks you to change `wrapper.ntservice.*`, `jvmSettings`, or
  anything else under the `appassembler-maven-plugin` block, confirm first
  whether that output is actually deployed anywhere for this service before
  spending time on it — the grep evidence above says it currently isn't.
- `MainWithJetty.IMPLEMENTATION_VERSION` is read via
  `MainWithJetty.class.getPackage().getImplementationVersion()`, which is
  only populated from a jar manifest's `Implementation-Version` entry
  (`maven-jar-plugin`'s `addDefaultImplementationEntries=true`). Running the
  class from `target/classes` (e.g. straight from an IDE) rather than from
  the packaged jar will log `Starting UserAdminService version null` — that's
  a packaging artifact, not a real version regression.
