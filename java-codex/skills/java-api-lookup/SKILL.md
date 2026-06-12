---
name: java-api-lookup
description: Look up accurate, version-exact API documentation for any Java/Maven/Gradle library or class — method signatures, constructor parameters, return types, available methods, constants, and usage examples. Use whenever writing, reviewing, or debugging Java/Kotlin/Scala code against a third-party JVM library and you need to confirm an API instead of guessing, and before reading raw .java source from a JAR. Triggers on questions like "what methods does X have", "how do I construct Y", or "what are the args for Z" for any Maven or Gradle dependency. Prefer this over context7 or reading source JARs for JVM artifacts.
---

# Java API lookup

When you need API details for a Java/Maven/Gradle library — to write
correct code against it, or to verify an unfamiliar signature — delegate
the lookup to the **java-api-researcher** agent (via the Agent/Task tool).
It owns a persistent, cross-project cache and extracts the library's public
API on first use, so subsequent lookups are instant and token-cheap.

## How to use

Spawn the `java-api-researcher` agent with just two things:

- the class or method you need, and
- the library coordinates if you know them (`groupId:artifactId[:version]`),
  otherwise a fully-qualified or simple class name.

Example prompts to the agent:

- `Look up io.vertx.core.http.PoolOptions from io.vertx:vertx-core`
- `What methods does org.apache.commons.lang3.StringUtils expose?`
- `Show the constructors for com.fasterxml.jackson.databind.ObjectMapper`

The agent returns a compact per-class API summary (declaration, Javadoc,
usage notes, signatures, constants, inner types). If you later need actual
implementation source for one class, ask the agent for it explicitly.

## Rules

- Provide only the coordinates and the class/method you need. Do NOT add
  instructions about caching, refreshing, extraction, or file paths — the
  agent manages its own cache lifecycle.
- Do NOT Glob/Read into the java-codex cache directory — let the agent own
  its data store.
- Do NOT unzip, read, or download source JARs yourself — go through the agent.
- Do NOT invoke the `/java-codex:*` slash commands from inside this flow;
  those are human entry points, not agent tools.
