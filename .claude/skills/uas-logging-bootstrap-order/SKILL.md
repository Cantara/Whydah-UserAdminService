---
name: uas-logging-bootstrap-order
description: Explains the exact order of the four lines in MainWithJetty's static initializer (reset JUL, remove root handlers, install SLF4JBridgeHandler, THEN set JUL root level to ALL) — all of which run before the class's own `log` field is created — and why swapping any two of them, or moving one out of the static block, silently drops startup log lines rather than throwing. Use this when touching MainWithJetty.java's static block or field order, when startup logs (Jetty/Jersey/Spring boot messages) are missing or truncated in UserAdminService but logging otherwise "works", or when porting this same JUL-to-SLF4J bootstrap pattern to another Whydah service's Main class.
---

# UAS logging bootstrap order (MainWithJetty static initializer)

`src/main/java/net/whydah/admin/MainWithJetty.java`, lines 50-55:

```java
static {
    LogManager.getLogManager().reset();
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
    LogManager.getLogManager().getLogger("").setLevel(Level.ALL);
}

private static final Logger log = LoggerFactory.getLogger(MainWithJetty.class);
```

This is a narrow but real gotcha: the four static-block lines must run **before** `log` is
created, and in this exact relative order among themselves. Getting either wrong doesn't throw —
it just makes early startup log lines (Jetty, Jersey, Spring boot noise that goes through
`java.util.logging`) vanish, which is much harder to debug than a crash.

## Why the block has to run before the `log` field

Java initializes a class's static block and static field initializers in textual/declaration
order at class-init time (JLS 12.4.2), all of it before `main()` is ever invoked. `log =
LoggerFactory.getLogger(MainWithJetty.class)` is the **first** SLF4J `getLogger()` call in this
class, which is what triggers Logback to fully initialize — including processing
`src/main/resources/logback.xml`'s `LevelChangePropagator` (`resetJUL=true`), which itself calls
`LogManager.getLogManager().reset()` as part of Logback's own startup.

The static block is placed *above* the `log` field specifically so that `SLF4JBridgeHandler` is
already installed on the JUL root logger by the time that reset/sync happens. Git history shows
this is not theoretical: before commit `fc7b028` ("add slack notification and fix logging
initialization issue"), the four lines lived inside `main()` instead, *after* `log` had already
been declared as a static field higher up the class. Any JUL-based logging that happened while
the class was loading — before `main()`'s body got to the bridge-install lines — had no handler
to catch it and was dropped on the floor. Moving the same four lines into a static block ahead of
the `log` field is literally the fix; reverting that ordering (e.g. moving the block below `log`,
or back into `main()`) reintroduces the exact same bug.

## Why the order *within* the block also matters

1. **`reset()` first.** `LogManager.reset()` removes *all* handlers from *all* loggers in the JUL
   `LogManager`, including any handler already attached to root (the JDK's default
   `ConsoleHandler`, or — if this ever ran twice — a previously-installed bridge handler). If you
   call `SLF4JBridgeHandler.install()` before `reset()`, `reset()` immediately tears the bridge
   handler back off root, leaving JUL with no handler at all and silently swallowing every JUL
   record from that point on, not just early ones.
2. **`removeHandlersForRootLogger()` then `install()`.** This pair is the standard SLF4J-recommended
   idiom (belt-and-suspenders against a stale bridge handler if this code path ever runs more than
   once in the same JVM) before attaching the one bridge handler that routes JUL records into
   SLF4J/Logback.
3. **`setLevel(Level.ALL)` last.** JUL's root logger defaults to `INFO`. That default filtering
   happens *inside java.util.logging, before a record ever reaches the bridge handler* — so even
   with the bridge correctly installed, any JUL `FINE`/`FINER`/`FINEST`/`CONFIG` record would be
   dropped at the JUL layer regardless of what level Logback's own loggers are configured at. This
   line removes that filter so Logback's own `<logger>` levels in `logback.xml` are the only ones
   that apply. It has to come after `install()` only in the sense that the install/reset ordering
   above is the load-bearing part; what actually matters for this line is simply that it runs
   before any library starts emitting JUL records, i.e. inside this same static block, not later
   in `main()`.

The in-code comment above the block (lines 36-49) already documents steps 1-4 at a high level and
notes that `logback.xml`'s `LevelChangePropagator` keeps JUL levels in sync with Logback
automatically *after* startup — so `setLevel(ALL)` is only covering the brief window before
Logback's config has loaded, not a permanent setting.

## What this means in practice

- If someone "cleans up" `MainWithJetty` and hoists the static block below the `log` field (or
  inlines it into `main()` again for readability), don't approve it without checking: the symptom
  on a real run is that the three `log.info("===...")` / `log.info("Starting UserAdminService
  version {}", ...)` banner lines at the very top of `main()` (lines 79-81) still print fine
  (those are SLF4J calls made directly against an already-bridged Logback, unaffected), but any
  JUL-origin noise from Jetty/Jersey/Spring classes that get touched *during class loading or
  early Spring context construction* — before those three banner lines even run — goes missing
  with no error anywhere.
- This is specific to `MainWithJetty`; it doesn't generalize to "always bridge JUL before getting
  a logger" as a project-wide rule to recite — check each Whydah service's own Main class for
  whether it has the same static-block pattern or something else before assuming this applies.
