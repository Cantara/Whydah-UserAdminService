---
name: uas-config-property-precedence
description: Explains that UserAdminService resolves config properties through two independent Spring mechanisms (the <context:property-placeholder> in applicationContext.xml and the @PropertySources on ApplicationConfig.java) with OPPOSITE override precedence between ./useradminservice_override.properties and ./config/useradminservice_override.properties, plus a third, inert File.exists() check in MainWithJetty.main() that only logs and never feeds Spring. Use this when "my override file isn't applied", when a @Value-injected value disagrees with what MainWithJetty's startup log or SpringProperties/ApplicationPropertiesHolder reports, or before touching ApplicationConfig.java, applicationContext.xml's property-placeholder, or MainWithJetty's config-location block.
---

# UAS config property precedence: two resolvers, opposite winners

UserAdminService has **two separate Spring property-loading mechanisms** active in the
same process, each with its own location list and its own, *different*, override
rule. A value you put in `./useradminservice_override.properties` can win for some
consumers and lose for others, simultaneously, on the same run. There's also a third,
disconnected piece (a manual `File.exists()` check in `MainWithJetty`) that looks like
it participates in this but doesn't.

## Mechanism 1 — XML property-placeholder (drives `@Value` and `${...}` in XML)

`src/main/resources/applicationContext.xml:11-16`:

```xml
<context:property-placeholder
        location="classpath:useradminservice.properties,
     classpath:useradminservice_override.properties,
     file:./config/useradminservice_override.properties,
     file:./useradminservice_override.properties"
        ignore-resource-not-found="true" order="1"/>
```

This becomes a `PropertySourcesPlaceholderConfigurer`, whose embedded value resolver is
what actually resolves every `@Value("${...}")` in the codebase (`UASCredentials`,
`SecurityFilter`'s `${securitytokenservice}`/`${securitytokenservice.appid}` constructor
args in the same XML file, `SignupService`, `HealthResource`, every `Uib*Connection`,
`USSReporter`, etc.) and every literal `${...}` in `applicationContext.xml` itself.

Spring loads these four locations into **one shared `Properties` object**, in order,
via plain `Properties.load()` — so for a duplicate key, **the last location in the list
wins**: `file:./useradminservice_override.properties` (listed last) beats
`file:./config/useradminservice_override.properties` (third), which beats the
`classpath:useradminservice_override.properties` entry, which beats the base
`classpath:useradminservice.properties`.

Note the second location, `classpath:useradminservice_override.properties`: there is no
such file under `src/main/resources` today, so it's silently skipped
(`ignore-resource-not-found="true"`). If anyone ever bundles one into the jar's
classpath to "ship a default override", it would take priority over the base
properties for every `@Value`-driven bean, but it is **not visible to Mechanism 2
below at all** — it's not one of the three `@PropertySource` locations.

## Mechanism 2 — `@PropertySources` on `ApplicationConfig` (drives raw `Environment.getProperty`)

`src/main/java/net/whydah/admin/config/ApplicationConfig.java:15-20`:

```java
@Configuration
@PropertySources({
    @PropertySource("classpath:useradminservice.properties"),
    @PropertySource(value = "file:./useradminservice_override.properties", ignoreResourceNotFound = true),
    @PropertySource(value = "file:./config/useradminservice_override.properties", ignoreResourceNotFound = true)
})
public class ApplicationConfig { ... }
```

`ApplicationConfig` is picked up by `applicationContext.xml`'s
`<context:component-scan base-package="net.whydah.admin">` (it's a plain `@Configuration`
class, which is itself a `@Component`), so this is processed in the **same**
`ApplicationContext` as Mechanism 1 — it's not an alternative, it's additional.

Spring's `@PropertySource` processing does **not** behave like the XML list. Each
newly-declared source is inserted with `MutablePropertySources.addBefore(mostRecentlyAddedName, this)`
(`PropertySourceProcessor.addPropertySource`, verified against the actual
`spring-context`/`spring-core` 6.2.x jars this pom resolves — `pom.xml` pins
`spring.version=6.2.17`). The net effect is the **reverse** of what you'd guess from
reading top to bottom: **the last-declared `@PropertySource` ends up with the highest
priority**. Tracing the three entries above gives final search order
`config override → root override → classpath base` — i.e.
`file:./config/useradminservice_override.properties` **wins over**
`file:./useradminservice_override.properties`.

This Environment (with these 3 sources, nothing from Mechanism 1) is what
`ApplicationConfig.applicationProperties()` reads via `env.getProperty(key)`, what feeds
`ApplicationPropertiesHolder.getProperty()`, and in turn what `SpringProperties.getString()`
(`src/main/java/net/whydah/admin/SpringProperties.java`) checks first, before system
properties and before its own `Environment` fallback.

## The contradiction this produces

Put a different value for the same key in `./useradminservice_override.properties`
(repo root / CWD) and `./config/useradminservice_override.properties`, and:

- Every `@Value("${key}")`-injected bean gets the **root** file's value (Mechanism 1,
  last-listed-wins).
- `ApplicationConfig.applicationProperties()`, `ApplicationPropertiesHolder.getProperty()`,
  and `SpringProperties.getString()` all get the **`./config/`** file's value
  (Mechanism 2, last-declared-wins).
- `MainWithJetty.main()`'s own "Resolved configuration" log block
  (`src/main/java/net/whydah/admin/MainWithJetty.java:113-120`, `env.getProperty(key)` in a
  loop over `service.port`, `myuri`, `useridentitybackend`, `applicationid`, etc.) prints
  the **`./config/`** value too — since it reads `context.getEnvironment()` from the same
  `ClassPathXmlApplicationContext("applicationContext.xml")`, so the log can tell you one
  value while the actually-injected beans are running on a different one.

Two fully independent `ApplicationContext` instances are built from this same
`applicationContext.xml` per process start — `MainWithJetty.main()`'s own
`new ClassPathXmlApplicationContext("applicationContext.xml")` (used only for the startup
log + the two valuereporter threads), and the `ContextLoaderListener` configured in
`src/main/webapp/WEB-INF/web.xml:8-15` (`contextConfigLocation` =
`classpath:applicationContext.xml`), which backs the real web app (`SecurityFilter` via
`DelegatingFilterProxy`, the Jersey resources, everything that handles a request). Both
contexts re-read both mechanisms independently from disk — this isn't a caching issue,
it's two separate resolutions of the same ambiguous precedence, every time the process
starts.

## The dead third mechanism — `MainWithJetty`'s `File.exists()` check

`src/main/java/net/whydah/admin/MainWithJetty.java:83-92`:

```java
String configPath = System.getProperty("config.location", "./");
System.setProperty("config.location", configPath);

File externalProps = new File(configPath + "useradminservice_override.properties");
if (externalProps.exists()) {
    log.info("External properties found at: {}", externalProps.getAbsolutePath());
} else {
    log.info("No external properties at: {}", externalProps.getAbsolutePath());
}
```

This looks like it's gating or at least describing which override gets loaded. It is
not:

- It only ever checks `configPath + "useradminservice_override.properties"` — the
  **root** filename. It never checks `./config/useradminservice_override.properties`,
  so it can log `"No external properties at: ./useradminservice_override.properties"`
  while Spring is, in that same run, happily loading
  `./config/useradminservice_override.properties` via both mechanisms above.
- The result (`externalProps.exists()`) is used for nothing but the log line. The very
  next statement, unconditionally, does
  `new ClassPathXmlApplicationContext("applicationContext.xml")` — this check cannot
  skip, redirect, or influence that call in any way.
- `config.location` (default `"./"`, overridable with `-Dconfig.location=...`) only
  changes *where this dead check looks*. It is not read anywhere else — Mechanism 1 and
  Mechanism 2 both hardcode literal `./` and `./config/` in their resource locations, so
  setting `-Dconfig.location=/etc/uas/` does not relocate Spring's actual search path,
  only this log line's path.
- Immediately below it, `MainWithJetty` also loads a **fourth**, fully separate copy of
  the base properties straight from the classpath into a local `fallbackProps`
  (lines 94-105, via `ClassLoader.getSystemResourceAsStream("useradminservice.properties")`)
  — used only as the `getProperty(key, fallbackProps.getProperty(key, default))` default
  for `reporterHost`/`reporterPort`/`appName` a few lines later (129-137). This one never
  sees either override file at all, by design — it's a last-resort default, not a
  config source anyone should expect overrides to reach.

## Debugging recipe

When an override "isn't applied", first identify which consumer is wrong:

1. **A `@Value`-wired field/constructor param is wrong** → check
   `./useradminservice_override.properties` at the process's CWD first (Mechanism 1,
   last-listed-wins); `./config/...` only matters here if the root file doesn't define
   that key.
2. **`SpringProperties.getString()`, `ApplicationPropertiesHolder`, or the
   `env.getProperty(...)` call in `ApplicationConfig`/`MainWithJetty.main()`'s startup
   log looks wrong** → check `./config/useradminservice_override.properties` first
   (Mechanism 2, last-declared-wins).
3. **The startup log says "No external properties at: ..."** → that line is informative
   about the root path only, in the dead check above. It proves nothing about whether
   either Spring mechanism actually loaded an override, and it says nothing about
   `./config/`.
4. Confirm the process's actual CWD (both `./` and `./config/` are resolved relative to
   it, not to the jar's location) before concluding a file "isn't being found" at all.
