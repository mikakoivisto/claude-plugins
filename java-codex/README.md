# java-codex

A Claude Code plugin that gives Claude fast, token-efficient access
to any Maven or Gradle library's API — extracted once, cached forever.

## Why this exists

When Claude needs to use a Java library, it typically downloads and reads
raw `.java` source files — hundreds of lines per class, including method
bodies, private members, and imports. This is slow, expensive on tokens,
and repeated from scratch every session.

java-codex fixes this by extracting the public API surface once into
compact, structured Markdown summaries (~30 lines per class) that
persist across sessions and projects.

|                    | Native Claude         | context7              | java-codex                     |
|--------------------|-----------------------|-----------------------|--------------------------------|
| **Coverage**       | Training data only    | Popular libs with docs| Any Maven/Gradle artifact      |
| **Version match**  | Training cutoff       | May differ from project| Exact version from your project|
| **Persistence**    | Per-session           | Fetched each time     | Permanent local cache          |
| **Format**         | Raw .java source      | Varies by library     | Consistent per-class .md       |
| **Token cost**     | High (full source)    | Medium (full pages)   | Low (API summary only)         |
| **Offline**        | No                    | No                    | Yes, after first extract       |

## How it works

Two agents with a clear separation of concerns:

- **java-api-researcher** — the cache-aware lookup agent. Checks the
  local cache first, resolves class names and coordinates, and only
  delegates to the extractor on a cache miss.

- **java-api-extractor** — the extraction orchestrator. Locates the
  source JAR (downloading it if needed) and runs the bundled
  **JavaParser-based extraction tool**, which deterministically parses
  every source file and writes the per-class .md summaries and manifest
  in seconds — no LLM tokens spent on parsing. A 650-class library like
  vertx-core extracts in about 2 seconds. For libraries that publish no
  sources JAR, it falls back to `javap`-based extraction.

The extraction tool compiles itself on first use (cached in the plugin
data directory) and fetches its single dependency, `javaparser-core`,
via Maven.

Cache structure (at `${CLAUDE_PLUGIN_DATA}/`):

```
<groupId>/<artifactId>-<version>/
├── manifest.md                    # library overview, package listing
└── classes/                       # one .md per public type
    ├── com.example.Foo.md
    └── com.example.bar.Baz.md
```

Each per-class `.md` includes: type declaration, Javadoc summary,
usage notes with code examples, method signatures, constants, and
inner types — everything Claude needs to write correct code, nothing
it doesn't.

## Automatic use

You don't have to run a command for Claude to benefit. The plugin
ships a **`java-api-lookup` skill** whose description is advertised in
every session, so Claude reaches for the cache on its own whenever it
needs a real signature, constructor, or usage example for a JVM
library — before guessing or reading raw source. The skill routes to
the `java-api-researcher` agent, which owns the cache.

The optional CLAUDE.md block from `/java-codex:setup` reinforces this,
but is no longer required for autonomous use.

## Commands

| Command | Description |
|---------|-------------|
| `/java-codex:lookup <query>` | Look up API docs by coordinates, class name, or library name |
| `/java-codex:extract-deps` | Pre-populate cache for all project dependencies |
| `/java-codex:refresh <coords>` | Re-extract a cached library (or `--all`) |
| `/java-codex:cache list\|info\|remove\|stats` | Manage the cache |
| `/java-codex:setup` | Show CLAUDE.md integration instructions |

## Requirements

- **JDK** on PATH (`java`, `javac`, `jar`, `javap`) — JDK 17 or newer
- **Maven** on PATH (`mvn`) — used to download source JARs and the
  extractor's parser dependency
- Works with both Maven and Gradle projects (Gradle's dependency cache
  is searched for JARs too)

## Quick start

1. Add the marketplace and install the plugin:

```
/plugin marketplace add mikakoivisto/claude-plugins
/plugin install java-codex@mikakoivisto
```

2. Run setup to get the CLAUDE.md block:

```
/java-codex:setup
```

3. Pre-populate the cache for your current project:

```
/java-codex:extract-deps
```

4. Look up any library or class:

```
/java-codex:lookup org.apache.commons:commons-lang3:3.14.0
/java-codex:lookup org.apache.commons.lang3.StringUtils
/java-codex:lookup StringUtils
```

## Cache location

```
${CLAUDE_PLUGIN_DATA}/
```

This is the plugin's persistent data directory, managed by Claude Code.
Shared across all projects. Extract once, use everywhere.

## License

MIT
