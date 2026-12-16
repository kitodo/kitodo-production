# Guidance for contributors and AI coding agents

This file preserves institutional knowledge about **Kitodo.Production** that cannot reliably be inferred from compilable code and tests alone. It is intended for both human contributors and AI coding agents. Read it before changing behavior, and use it alongside the source code, tests, issue requirements, and the [Kitodo coding guidelines](https://github.com/kitodo/coding-guidelines). The guidelines are binding, except for their Kitodo.Presentation-specific section, which is not relevant here.

This document describes existing behavior, historical reasons, known limitations, and development expectations. **Descriptions of historical architecture are not instructions to reproduce its shortcomings.** If this file conflicts with observed code or an explicit issue requirement, investigate and raise the discrepancy rather than silently choosing one.

## 1. What this application is for

Kitodo.Production (often simply **Production**) grew out of digitization departments of German research and state libraries. It is now used by libraries, archives, museums, and digitization service providers. It is maintained in the context of the German nonprofit association **Kitodo. Key to digital objects e.V.** (the *Kitodo association*), whose members include using institutions and software service providers.

The application supports three intertwined areas:

1. **Bibliographic metadata processing:** importing, converting, merging, updating, and exporting metadata. This is cross-cutting functionality, not a single dedicated web page.
2. **Metadata editing:** an interactive, largely single-page editor for arranging images and other media, assigning logical structure, and describing digitized works. Typical material is paged media, but audio and video are also supported. The result is persisted as METS XML with associated content files.
3. **Digitization workflow management:** coordinating people, tasks, projects, and processes. Most of the web interface outside the metadata editor belongs to this area.

The application was designed for distributed collaboration over the web, potentially across institutions and countries. A process may be scanned at one site and described or checked elsewhere. Its users care about established workflows, long-lived data, interoperability, and quality; a technically elegant change that disrupts these may be a regression.

The codebase has evolved over more than two decades, through multiple Java versions, frameworks, and architectural experiments. Some terminology is misleading, some abstractions are incomplete, and some apparently redundant code preserves compatibility with real installations.

## 2. Principles for changes

- **Understand before simplifying.** Investigate the reason for unusual code, interfaces, configuration, and workarounds before replacing them. Do not assume that a static-analysis warning proves a historical compatibility mechanism is wrong.
- **Make the smallest effective change.** A bug-fix pull request should address the bug, not perform unrelated cleanup. Preserve unchanged lines, formatting, imports, and structure where practical so humans can review the diff. A necessary indentation change is fine; gratuitous reformatting is not.
- **Separate refactoring.** Propose significant restructuring in a separate GitHub issue, branch, and small, independently reviewable pull request. It may proceed alongside a fix, with rebases as needed; do not bury it in the bug fix.
- **Ask when behavior is ambiguous.** An odd feature may be deliberate, obsolete, or relied upon by one institution. Investigate before deciding. The [Community Board](https://github.com/kitodo/kitodo-production/wiki/Community-Board-(Kitodo.Production)) can advise on domain behavior; **release management is responsible for acceptance**. Domain questions are also discussed in GitHub Discussions, commonly in German; technical improvement proposals belong in issues.
- **Do not change external contracts casually.** Existing behavior, scripts, persisted identifiers, file layouts, search syntax, and configuration may be consumed by installations even if not formally called APIs. Investigate dependents before changing or removing them. When institutional needs conflict, a configurable option may be preferable to forcing a single behavior.
- **Use existing facilities.** First learn the frameworks, services, and abstractions already in use. Do not add another architectural layer or reimplement a framework feature simply because the existing mechanism is unfamiliar.
- **Design for varied configurations and scale.** Do not assume one workflow, ruleset, institution, operating system, or database. Consider installations with **one million or more processes**, migration time, and operational downtime before changing persistence, indexing, or file layout. Performance bottlenecks vary considerably between installations; measure rather than assume.
- **Explain the change in the pull request.** State the problem, the intended behavior, the solution, relevant design choices, compatibility and migration implications, and tests performed. Put essential explanations in the PR description, not only commit messages: release management commonly squash-merges commits.

The association's coding guidelines remain authoritative for code style and contribution practice. The guidance here adds Production-specific context rather than duplicating them.

## 3. Terminology and architectural traps

Names are sometimes imperfect translations from German or remnants of older designs. Do not infer responsibilities from names alone.

- **Core** means the web application in the Maven module `Kitodo` (often referred to as `kitodo`).
- **`Kitodo-API` is not an external/public API.** It contains interfaces and shared classes visible to Core and other modules.
- **`Authority` means an individual permission**, not a separate authority institution.
- Workflow task states: `locked` = not yet available to start; `open` = available; `in_work` = being worked on; `closed` = finished.
- The word **Service** names more than one unrelated mechanism; **Helper** is similarly broad.
- Database tables usually correspond to objects; join tables often use `foo_x_bar`. Notably, `workpiece_x_property`, `template_x_property`, and `process_x_property` populate distinct `List<Property>` relationships on `Process`; see [issue #3335](https://github.com/kitodo/kitodo-production/issues/3335).
- Further naming discussions: [misnomer issues](https://github.com/kitodo/kitodo-production/issues?q=misnomer), [metadata terminology issue #4317](https://github.com/kitodo/kitodo-production/issues/4317), and [service loader issue #4548](https://github.com/kitodo/kitodo-production/issues/4548).

### Modules are not interchangeable plugins in practice

The modular design was introduced during the transition from Production 2 to 3, partly to disentangle tightly coupled code and partly to emulate the older plugin mechanism. The intention was interchangeable implementations, but **all existing modules are effectively integral parts of the application**. Do not assume multiple implementations can be selected by identifier, or that a module can be replaced while the application runs.

Modules are built separately and must be available **before application startup**. They are loaded from a module directory. **Never leave multiple versions of the same module there:** selection is unpredictable and may differ after a restart. When debugging unexpected behavior, inspect the deployed module JARs, not just the current source tree. IDE execution may require manually rebuilding modules.

Originally, modules each implemented an interface in `Kitodo-API`. The API module has since accumulated additional shared classes. `Kitodo-DataManagement` is a notable exception to the usual module-loading mechanism. Module implementations compile against `Kitodo-API`, **not against Core**; do not introduce Core dependencies into them.

The historical ambition of independently distributed, interchangeable modules has not been realized. There are also licensing concerns around building third-party modules against GPL-licensed `Kitodo-API`; do not assume this is a legally established plugin extension model. Replacing the loader architecture with ordinary classpath dependencies would be a **separate, explicitly reviewed architecture change**, not incidental cleanup.

### Two different service mechanisms

1. **Module-backed services** are accessed through `org.kitodo.serviceloader.KitodoServiceLoader.loadModule()`. Their service classes generally live in individual subpackages of `org.kitodo.production.services`, with implementations in modules.
2. **Database/business-logic services** are obtained through `org.kitodo.production.services.ServiceManager`. They live in `org.kitodo.production.services.data` and extend `BaseBeanService`; they form an access layer around database beans.

Use the appropriate manager/loader rather than casually constructing service implementations. Existing code is inconsistent about storing module-backed services in fields versus obtaining services on demand; follow the relevant local pattern. Services may call other services subject to module compilation boundaries. A module implementation cannot directly use Core's `ServiceManager` services.

Useful existing entry points:

- Process data directory: `org.kitodo.production.services.data.ProcessService.getProcessDataDirectory(Process)`.
- Current user: `org.kitodo.production.services.data.UserService.getCurrentUser()`.
- Configuration: static methods on `org.kitodo.config.KitodoConfig`.
- Localized messages: `org.kitodo.production.helper.Helper.getTranslation(Locale, String, String...)`.
- File management: `org.kitodo.api.filemanagement.FileManagementInterface` and `org.kitodo.filemanagement.FileManagement`.

File management was intended to abstract away the assumption that every process lives under one directory tree, but this generalization is incomplete. Prefer established path/file services to new hard-coded path construction; verify what the abstraction actually guarantees.

## 4. Persistent data and metadata

### Internal METS is a persistence representation, not arbitrary extensible XML

The internal METS representation is the authoritative persisted metadata for a process. The Java data objects live under `Kitodo-API/src/main/java/org/kitodo/api/dataformat`; conversion between those objects and internal METS is implemented under `Kitodo-DataFormat/src/main/java/org/kitodo/dataformat/access`. Some conversion classes are named after METS constructs for historical reasons, although their responsibilities correspond closely to the Java data objects.

Reading involves JAXB-bound METS structures and conversion into the application's data model; saving converts back. **Arbitrary XML additions are not necessarily round-tripped.** If an element or attribute has no representation in the Java model/conversion, it may be ignored or lost on the next save. Do not promise lossless preservation merely because the input XML parses. Verify round trips with representative fixtures.

The original design assumed Production was the only editor of internal METS. In practice, institutions and scripts sometimes edit these files directly. Such editing is an informal integration point, not a guarantee of arbitrary extension support. Changes made externally while a user has the metadata editor open can be overwritten when that editor saves.

Internal METS and exported METS are **different dialects** with different purposes. Do not collapse them or assume a direct, reversible transformation. Exported METS is not currently a generally supported re-import format.

### Export pipeline and XSLT

Export first constructs an **in-memory intermediate METS** from the internal model, adding project configuration, resolving references, and resolving file paths. An **XSLT stylesheet** then performs most of the mapping into final exported METS. **Implement mappings in XSLT when reasonably possible**, rather than moving them into Java.

A ruleset name selects an XSLT stylesheet with the **same name**. When adding a ruleset, provide a matching stylesheet (possibly adapted from an existing one) or export will fail. Look in `Kitodo/rulesets` and `Kitodo/src/main/resources/xslt`. The ruleset itself is not used to validate or transform imports/exports; its name determines the export stylesheet selection.

### Rulesets model an institution's domain

A ruleset is an XML document defining permissible structure types, metadata fields and types, required metadata, and permissible nesting. It directly governs metadata editing and validation, **not the general metadata import/export conversion**. Metadata unknown to the ruleset is not automatically discarded on reading: the editor highlights it for human attention, and validation should report it as an error.

Rulesets are expected to be customized for institutions and collections. Do not assume bundled rulesets exhaust the domain or are production-ready templates:

- `subhh.xml` is a relatively useful starting point for some library collections.
- `simple-book.xml` is intentionally too rudimentary for many real workflows.
- `dfg-viewer.xml` models a DFG Viewer-oriented subset of MODS but is cumbersome for practical editing.

Consult `Kitodo/rulesets/ruleset.xsd` and the [ruleset documentation](https://github.com/kitodo/kitodo-production/wiki/Regelsatz-3.x). Update the schema and documentation when extending ruleset functionality. Archives, museums, music collections, and specialized holdings may need substantially different models.

### Physical and logical structures are distinct

METS distinguishes `structMap TYPE="PHYSICAL"` (media/page sequence) from `structMap TYPE="LOGICAL"` (intellectual organization), linked by references. The physical sequence determines the order of Next/Previous page navigation in viewers and the thumbnail filmstrip in the editor. Do not assume a one-to-one correspondence between logical elements and pages.

The metadata editor supports a **combined tree** (`Workflow.separateStructure = false`) and **separate logical/physical trees** (`true`). In separate-tree mode, editing logical structure should not change physical order. In combined-tree mode, moving pages **can also change physical order**; this is existing behavior, although finer-grained permission controls have been under development. Do not assume those controls are already deployed.

Combined-tree presentation supports limited, linearly ordered overlaps (for example, one page ending one chapter and starting another). More complex cross-references require separate-tree mode. Treat UI tree nodes as a presentation of relationships, not proof that the underlying structures form one simple tree. Preserve references, identifiers, order, and metadata during edits.

### File layout and identifiers are integration contracts

Traditionally, a `Process` has a directory named after its inherited database ID under the `metadata` directory, containing its internal METS file and associated files. Each METS `fileGrp` represents a file category, such as thumbnails or OCR. External tools may rely on this arrangement. Do not silently change it, even if it scales poorly for installations with millions of processes.

Some METS element ID strings **must remain stable after first save**, because external institutional databases refer to them. See `org.kitodo.dataformat.access.PhysicalDivisionMetsReferrerStorage`. Never regenerate persistent identifiers merely to make XML look cleaner.

Process properties are another compatibility point: retain the ability to attach arbitrary key/value data to a process, even if the underlying `property` and related join tables are later redesigned.

## 5. Workflows, users, and permissions

### Workflow engine limitations

Institutions configure their own workflows; **never assume a fixed task sequence**. The custom engine supports sequential tasks, parallel groups, correction steps back to earlier stages, and conditions that mark tasks as already fulfilled. All tasks in a parallel group must be fulfilled before proceeding. Conditional completion can emulate alternatives, but **arbitrary workflow graph paths are not supported**, regardless of what the graphical editor may suggest. Workflow tasks can also invoke external commands.

A `Template` (production template) associates a workflow, ruleset, and other production settings with permitted projects. Its `List<Task>` is copied when a process is created. Editing a workflow updates the task lists of templates that use it, **not the already copied lists in existing processes**. The existing process's own task list is authoritative. Its task list may consequently disagree with a PNG visualization of the current workflow definition.

### Roles, tenants, and authorization

Users may have multiple roles; effective permissions are the union of their roles' permissions **in the active tenant**. Roles are tenant-specific: identically named roles in different tenants can have different permissions. Users can switch active tenant, and a few permissions are global because their effects cross tenant boundaries. Tasks are associated with roles, controlling which users see them in their task lists.

The user list is global rather than divided into user groups. **Do not assume tenant data is comprehensively isolated**: tenant-specific configuration and permissions exist, but data separation is incomplete. Explicitly examine tenant context and access control for affected operations.

UI authorization distinguishes a function the user **may not access** (not rendered) from one the user **may access but cannot currently perform** (disabled). Preserve this distinction and enforce permissions server-side; do not rely on client-side appearance as a security boundary.

For LDAP authentication, both `login` and `ldapLogin` can identify a user. Login identifiers must be unique **across both columns**, including within the same user record; otherwise lookup may return multiple matches and authentication can fail. LDAP can be used solely for login or, in some installations, for provisioning local/Samba-linked accounts. Do not remove the latter configuration and behavior merely because it is uncommon; see the [installation guide](https://github.com/kitodo/kitodo-production/wiki/Installationsanleitung-f%C3%BCr-Kitodo.Production-3.X).

## 6. Scripts and operating-system integration

Historical server scripts are **real extension hooks**. Institutions may replace any supplied script and reuse its invocation and parameters for additional work. Do not remove a hook merely because Java NIO or another Java API can now implement its original purpose. If moving functionality into Java, preserve an equivalent callable hook with compatible parameters, even if its default implementation is empty.

The **CommandModule** invokes scripts/commands, including:

- `script_createDirUserHome`: at login when a user's directory needs creation.
- `script_createDirMeta`: when creating a process and its required subdirectories.
- `script_createSymLink`: when taking an image-reading/writing task into work, or via a manual action.
- `script_deleteSymLink`: when completing or returning such a task, or via a manual action.
- Configured workflow script/command tasks, automatic or user-triggered.

`Task.typeImagesRead` and `Task.typeImagesWrite` control image-access workflows. In installations configured with local Unix accounts, scripts may create symlinks and change file ownership: read-only quality control differs from permission to upload or modify scans. The actual setup is installation-dependent. Workflow commands run with the **Tomcat process's operating-system privileges**; consider security, ownership, quoting, and platform dependencies.

For automatic script tasks, **exit status `0` completes the task; a nonzero status leaves it `in_work`**. Do not change this contract inadvertently. Consult actual call sites for exact arguments; do not guess them from script names.

## 7. Java web application and persistence pitfalls

Kitodo.Production is a Java web application with JSP/JSF-era architecture and a Hibernate-backed database. Tomcat serves requests in separate threads; HTTP-session objects and Hibernate persistence contexts are **not interchangeable**. An entity retained across requests may be detached, and lazy-loaded associations may fail outside their originating persistence context. Do not share Hibernate sessions or managed entities across threads without an explicit safe design.

Some code contains repeated refresh/save operations or conventional loops that appear unnecessary. They may be workarounds for session and lazy-loading problems, or simply historical caution. Investigate before removing them. Sequential Java streams are not inherently multithreaded, but **parallel streams over Hibernate-managed entities or lazy collections are particularly risky**. Do not introduce parallelism casually.

Exceptions are commonly reported via `org.kitodo.production.helper.Helper.setErrorMessage(...)`. Use a `private static final org.apache.logging.log4j.Logger` in classes that log. At execution boundaries, especially independent `Runnable`/background threads, establish an **error barrier** so unexpected failures are logged rather than silently disappearing. Broad catches may be appropriate at these boundaries despite generic code-smell warnings; do not indiscriminately catch `Throwable` everywhere or suppress failures. Where there is no JSF request context, report to the log; ActiveMQ jobs may also report failures through ActiveMQ.

## 8. Configuration, builds, tests, and migrations

### Configuration and portability

`kitodo_config.properties` is deployed under the web application's `WEB-INF/classes` (for example under Tomcat's expanded webapp), **not** moved into the configurable external configuration directory. Some installations manually carry configuration forward or copy an older file during upgrades. Document new parameters with explanatory comments; prefer a missing-parameter default that preserves previous behavior where feasible. Obsolete parameters may be removed when appropriate.

Most contributors use IntelliJ IDEA on macOS or Linux, but **do not assume those are the only supported environments**. Windows deployments and Microsoft SQL Server have been used, with possible limitations. Avoid unnecessary platform-specific assumptions in application code and migrations. The project has also been developed with Eclipse; its module handling can be awkward.

### Build and verification

The established Maven build command is:

```sh
mvn clean install -P!development
```

Test categories include regular tests (run in normal Maven builds), integration tests enabled by `-Pall-tests`, and Selenium tests enabled by `-Pselenium`. Work progressively from focused/regular tests to integration and UI tests as relevant. **All required tests must pass before merge.** Do not claim a fix is verified merely because compilation succeeded. Report exactly which commands/tests ran, their results, and any unavailable environment or manual checks. Test coverage is not assumed to be uniform across subsystems.

### Database migrations and releases

Database schema changes are added as higher-numbered migrations under:

`Kitodo-DataManagement/src/main/resources/db/migration`

Flyway processes migrations during the build process. For releases, release management provides SQL files for database changes. Historically, a change in the **minor version** (for example, 3.6 to 3.7) generally includes database changes, while a **patch release** (for example, 3.6.2 to 3.6.3) does not and typically supplies updated modules. Treat this as a release convention to check, not a substitute for inspecting release instructions.

Before proposing a migration, evaluate existing data, backward compatibility, runtime on very large installations, rollback/recovery, and downtime. A migration that is fast on a developer database may be disruptive at production scale.

## 9. Workflow for agents working on issues

1. **Understand the request and domain semantics.** Identify whether it concerns metadata, editing, workflow execution, permissions, configuration, or integrations. Ask about ambiguous intended behavior rather than guessing.
2. **Trace existing paths first.** Find the relevant service mechanism, data model, conversion layer, ruleset, XSLT, script hook, and tests before adding new abstractions.
3. **Identify compatibility boundaries.** Check persisted METS IDs, process paths, script parameters, search/filter syntax (including saved searches such as `"key:value with spaces"`), configuration defaults, database schemas, and institution-specific rulesets/workflows.
4. **Consider installation diversity.** Check behavior with custom rulesets, different workflows and tenants, large datasets, and relevant operating systems/databases. Do not assume bundled sample configuration represents all deployments.
5. **Implement the smallest focused change.** Preserve human-reviewable diffs. Put unrelated refactoring into a separate issue and PR.
6. **Test semantics and round trips.** Besides the appropriate Maven suites, use representative METS/ruleset/workflow fixtures when data behavior changes; check that reads and saves do not silently lose information.
7. **Describe risks and verification in the PR.** Explain what changed and why, how existing installations are affected, migration requirements, and which tests ran. Raise unresolved domain questions for community discussion and release-management review.

Do not autonomously redesign modules, data formats, the workflow engine, or public integration contracts as part of a narrow fix. If a broader change is necessary, propose it explicitly and seek review.

## 10. Maintain this institutional memory

This file is **well-intentioned advice from experienced contributors, not infallible scripture**. It should evolve with the project. If an investigation reveals an incorrect or outdated statement, or an important compatibility constraint not captured here, propose a focused update to `AGENTS.md` in a reviewable PR. Distinguish confirmed current behavior from historical explanation, personal opinion, and proposed future architecture. Avoid duplicating implementation details that are easy to read directly from code, and do not turn this file into a change log.

Useful starting points: [repository](https://github.com/kitodo/kitodo-production/), [coding guidelines](https://github.com/kitodo/coding-guidelines), [ruleset documentation](https://github.com/kitodo/kitodo-production/wiki/Regelsatz-3.x), [installation guide](https://github.com/kitodo/kitodo-production/wiki/Installationsanleitung-f%C3%BCr-Kitodo.Production-3.X), and [Community Board](https://github.com/kitodo/kitodo-production/wiki/Community-Board-(Kitodo.Production)).
