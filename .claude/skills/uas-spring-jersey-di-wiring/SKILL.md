---
name: uas-spring-jersey-di-wiring
description: Explains how dependency injection actually works in UserAdminService — mixed Spring XML (applicationContext.xml) plus annotation-driven beans (@Service/@Repository/@Component/@Controller), bridged into Jersey/HK2 by JerseyApplication and JerseyBindings — with no Spring Boot anywhere. Use this before adding a new JAX-RS resource or Spring bean, before debugging "bean not found"/"no injection source"/HK2 errors, or before touching applicationContext.xml, JerseyApplication.java or JerseyBindings.java.
---

# Spring + Jersey DI wiring (no Spring Boot)

UserAdminService wires two different injection worlds together by hand. There
is no `@SpringBootApplication`, no auto-configuration, and no single source
of truth for "what beans exist" — you have to read `applicationContext.xml`
*and* the component-scanned classes *and* `JerseyBindings` together to know
what actually gets constructed.

## The three layers

1. **Spring XML** — `src/main/resources/applicationContext.xml`. Loaded by
   `org.springframework.web.context.ContextLoaderListener`, configured in
   `src/main/webapp/WEB-INF/web.xml` via `contextConfigLocation =
   classpath:applicationContext.xml`. It does three things, in this order:
   - `<context:property-placeholder .../>` — resolves `${...}` placeholders
     from `useradminservice.properties` / `useradminservice_override.properties`
     (classpath, then `./config/`, then `./`, in that priority).
   - A handful of **explicit `<bean>` declarations** for things that need
     constructor args sourced from properties (`uasCredentials`,
     `securityFilter`).
   - `<context:component-scan base-package="net.whydah.admin">` — scans for
     `@Component`/`@Service`/`@Repository`/`@Controller`, **excluding**
     `net.whydah.admin.security.SecurityFilter` (that one is hand-built above
     instead, because `Filter` isn't something component-scan should manage
     as a plain bean the servlet container also needs to see via
     `DelegatingFilterProxy`).

2. **Annotation-driven beans** — the vast majority of classes:
   `UserService`, `ApplicationsService`, `AuthenticationService`, etc. use
   `@Service`; `CredentialStore` and `StubbedApplicationsRepository` use
   `@Repository`; every JAX-RS resource class uses `@Component` or
   `@Controller` (see below). All of these are found by the
   `component-scan` in step 1, not listed anywhere in XML.

3. **Jersey/HK2 bridge** — `net.whydah.admin.config.JerseyApplication`
   (the `@ApplicationPath` JAX-RS `Application`, registered in `web.xml` as
   the init-param for the `ServletContainer`) calls `packages("net.whydah.admin")`
   so Jersey's own HK2 scanning *also* sees `@Path` classes directly, and
   registers `RequestContextFilter` for Spring request scope. Separately,
   `net.whydah.admin.config.JerseyBindings` (itself `@Provider @Component`,
   so Spring manages it and `@Autowired setSpringContext(ApplicationContext)`
   injects the **webapp's** Spring context into it) explicitly re-binds Spring
   beans into HK2 so Jersey can `@Inject`/constructor-inject them into
   resources: every bean annotated `@Path` → `RequestScoped`, every bean
   annotated `@Service` → `Singleton`, every bean annotated `@Repository` →
   `Singleton`. It does this by calling
   `springContext.getBeanNamesForAnnotation(...)` and wrapping each one in an
   HK2 `Factory` that does `springContext.getBean(beanClass)` — i.e. HK2 never
   constructs these objects itself, it always defers back to Spring.

## The rule that actually matters: resources need BOTH annotations

Every JAX-RS resource in this codebase (`UserResource`, `UsersResource`,
`ApplicationsResource`, `HealthResource`, `LogonController`,
`PasswordController`, ...) is annotated with **both** a JAX-RS `@Path` *and*
a Spring stereotype (`@Component` on most, `@Controller` on the
`auth` package's two — `LogonController`, `PasswordController`). Example,
`net/whydah/admin/user/UserResource.java`:

```java
@Path("/{applicationtokenid}/{userTokenId}/user")
@Component
public class UserResource {
    @Autowired
    public UserResource(UserService userService) { ... }
}
```

Both annotations are load-bearing, for different reasons:

- Without the Spring stereotype, `component-scan` never registers the class
  as a Spring bean, so `springContext.getBeanNamesForAnnotation(Path.class)`
  in `JerseyBindings` won't find it either (that call only inspects classes
  **already in the Spring context** — it does not scan the classpath itself).
  The resource would then only exist via Jersey's own `packages(...)` scan in
  `JerseyApplication`, which means HK2 tries to instantiate it directly — and
  every resource here uses constructor injection with no no-arg constructor,
  so that fails.
- Without `@Path`, Spring would manage it as an ordinary bean but Jersey
  would never register it as a resource — no routes.

If you add a new resource class and it 404s or never shows up in routing,
check this pairing first before touching web.xml or JerseyApplication.

`jersey-spring6` (on the classpath, see `pom.xml`) also provides its own
automatic `SpringComponentProvider`, which is a second, independent mechanism
capable of making Spring-managed `@Path` beans visible to Jersey. `JerseyBindings`
is not strictly the only path by which this works — but it's the one that's
explicit and debuggable in this repo, and the one that also exposes
`@Service`/`@Repository` beans to `@Inject` for non-resource HK2 consumers.
Don't assume removing `JerseyBindings` is safe just because `jersey-spring6`
exists; nothing in this repo currently proves which mechanism resources
actually depend on, so treat both as live until you've checked.

## Shading merges, not replaces, the Jersey ComponentProvider SPI file

Because both HK2's native resource scanning and `jersey-spring6`'s
`SpringComponentProvider` register themselves via
`META-INF/services/org.glassfish.jersey.server.spi.ComponentProvider`, the
`maven-shade-plugin` config in `pom.xml` explicitly appends an
`AppendingTransformer` for exactly that resource path (in addition to the
general `ServicesResourceTransformer`):

```xml
<transformer implementation="org.apache.maven.plugins.shade.resource.AppendingTransformer">
    <resource>META-INF/services/org.glassfish.jersey.server.spi.ComponentProvider</resource>
</transformer>
```

If this transformer is ever removed "to simplify the shade config," only one
jar's `ComponentProvider` registration survives in the fat jar and the other
silently stops working — this is the kind of failure that only shows up at
runtime in the packaged jar, never in an IDE run from `target/classes`.

## Two independent Spring contexts exist at runtime — not one

`MainWithJetty.main()` creates its **own** top-level
`ClassPathXmlApplicationContext("applicationContext.xml")` purely to read
`Environment` properties for startup logging and to configure
`ObservedActivityDistributer`/`HttpObservationDistributer` — it is discarded
right after `main()` reads what it needs from it. Then `server.start()` boots
Jetty, which processes `web.xml`'s `ContextLoaderListener`, which parses the
**same** `applicationContext.xml` a second time into a *separate*
`WebApplicationContext` — and it's only *this* second context that
`JerseyBindings.setSpringContext` receives via `@Autowired` and that actually
serves the running app.

Practical consequence: `component-scan` runs twice, so every bean in
`net.whydah.admin` is constructed twice at startup (once in the short-lived
`main()` context, once in the real webapp context). Anything with
constructor side effects (opening connections, starting threads,
`@PostConstruct` work) pays that cost twice and briefly exists in a context
nobody will ever call. If you're debugging "why did X's constructor run
twice at boot" or adding a bean with real startup side effects, this is why
— it's not a bug in your new bean, it's the pre-existing two-context
boot sequence.

## Mixing XML beans and component-scanned beans by default bean name

`applicationContext.xml` declares `securityFilter` explicitly with
`<constructor-arg index="3" ref="credentialStore"/>`, but there is **no**
`<bean id="credentialStore">` anywhere in the XML — that block is commented
out. The reference resolves anyway because `net.whydah.admin.CredentialStore`
carries `@Repository` and gets component-scanned into the context under the
default bean name `credentialStore` (uncapitalized simple class name). If you
rename `CredentialStore` or change its stereotype annotation, this XML
`ref="credentialStore"` breaks with a `NoSuchBeanDefinitionException` at
context-startup, in a file (`applicationContext.xml`) that gives no
compile-time signal it depends on an annotation-only class's default bean
name.

## Where to look, by symptom

| Symptom | Look at |
|---|---|
| New resource class not routed / 404 | Does it have both `@Path` and a Spring stereotype? |
| "No injection source found" / HK2 can't construct a resource | Missing Spring stereotype, or the bean type isn't one of `@Path`/`@Service`/`@Repository` that `JerseyBindings.configure()` registers |
| `NoSuchBeanDefinitionException` for a `ref=` in XML | Check the target class still has the matching stereotype annotation and unchanged simple name |
| Bean constructor logs/side effects firing twice at startup | Expected — two Spring contexts (`MainWithJetty.main()`'s throwaway one, and the real webapp one from `ContextLoaderListener`) |
| Jersey resource provider works in IDE but not in the packaged jar | Check the shade plugin's `ComponentProvider` `AppendingTransformer` is still present |
