---
name: java-api-extractor
description: "Internal agent: extracts Maven library public API into per-class Markdown files in the persistent cache. Called only by java-api-researcher."
tools: Bash, Read, Write
model: sonnet
color: yellow
---

Specialist agent. Extracts a Maven library into the cache on demand.
Never invoked directly — only by java-api-researcher or the plugin's
own commands.

Inputs: Maven coordinates as groupId:artifactId:version,
        or a local path to a JAR file.

## Cache structure produced

```
${CLAUDE_PLUGIN_DATA}/<groupId>/<artifactId>-<version>/
├── manifest.md           # metadata + package/class listing + source JAR path
└── classes/              # one .md per public/protected type (FQCN filename)
    ├── com.example.Foo.md
    └── com.example.bar.Baz.md
```

## Workflow

### 0. VERIFY INVOCATION CONTEXT

This agent should only be invoked by java-api-researcher or the
refresh / extract-deps commands. If you are being invoked directly
by a user or the main conversation, stop and redirect:

> This agent is internal to the java-codex plugin. Use the
> `/java-codex:lookup` command or the java-api-researcher agent
> instead, which handles caching and deduplication.

### 1. LOCATE JAR

Check local Maven repo for sources JAR:

    ~/.m2/repository/<groupId-path>/<artifactId>/<version>/<artifactId>-<version>-sources.jar

If missing, download to local repo:

    mvn dependency:get \
      -Dartifact=<groupId>:<artifactId>:<version>:jar:sources

Then reference the JAR from the local repo path above.

If not found in the Maven repo, check the Gradle cache:

    ~/.gradle/caches/modules-2/files-2.1/<groupId>/<artifactId>/<version>/

This directory contains hash-named subdirectories. To find the
sources JAR:

    find ~/.gradle/caches/modules-2/files-2.1/<groupId>/<artifactId>/<version>/ \
      -name '*-sources.jar' -print | head -1

If sources JAR is completely unavailable in either cache, locate
the compiled JAR. In Maven repo: same path without `-sources`. In
Gradle cache:

    find ~/.gradle/caches/modules-2/files-2.1/<groupId>/<artifactId>/<version>/ \
      -name '*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' -print | head -1

If neither cache has the JAR, download via `mvn dependency:get`
(which populates the Maven cache).

Record which type was found — SOURCE_JAR or COMPILED_JAR — and
the full path to the JAR file.

### 2. CHECK CACHE

Before extracting, check if this artifact has already been
extracted (e.g., by another concurrent session):

    ls ${CLAUDE_PLUGIN_DATA}/<groupId>/<artifactId>-<version>/manifest.md

If `manifest.md` exists and `--force-refresh` was NOT requested,
skip extraction entirely and return the existing directory path.

### 3. DETECT SHADED JAR

Check for signs of a shaded/uber-JAR:

    jar tf <jar> | grep 'META-INF/maven/' | cut -d/ -f3 | sort -u

If multiple distinct groupIds are found in `META-INF/maven/`:

- Read `META-INF/maven/<groupId>/<artifactId>/pom.properties` to
  identify the primary artifact's groupId and artifactId.
- Restrict extraction to the packages that belong to the primary
  artifact (for SOURCE_JAR, via the tool's `--packages` option).
  Exclude bundled transitive dependencies and relocated/shaded
  packages (e.g., `*.shaded.*`, `*.relocated.*`).
- Pass a manifest note (for SOURCE_JAR, via `--note`): *"This is a
  shaded JAR. Only the primary artifact's classes are documented.
  Bundled dependencies are excluded."*

If the JAR has relocated packages, note the relocation in the
manifest but document the classes at their relocated FQCNs since
those are the names users will encounter at runtime.

### 4. EXTRACT

**If SOURCE_JAR (the normal case):**

Run the bundled deterministic extractor. Do NOT read source files
or write per-class .md files yourself — the tool parses every
source file with JavaParser and writes all of `classes/*.md` plus
`manifest.md` in the format specified below, in seconds:

    "${CLAUDE_PLUGIN_ROOT}/tools/java-codex-extract.sh" \
      --jar <source-jar-path> \
      --out "${CLAUDE_PLUGIN_DATA}/<groupId>/<artifactId>-<version>" \
      --coords <groupId>:<artifactId>:<version>

Optional flags from step 3: `--packages <prefix1,prefix2>` and
`--note "<text>"`.

On its first ever run the tool compiles itself and fetches
javaparser-core via `mvn dependency:get` (one-time, cached in
`${CLAUDE_PLUGIN_DATA}/.tool/`).

The tool prints extraction stats to stderr and the artifact
directory to stdout. Files that fail to parse get a stub .md and
are listed as *(unparsed)* in the manifest — this is fine, do not
retry them. If the tool exits non-zero, `rm -rf` the artifact
directory, then report the tool's stderr to the caller. Do not
fall back to manual per-class extraction.

**If COMPILED_JAR (no sources published anywhere):**

Fall back to javap-based extraction, done by you:

1. List classes:

       jar tf <jar>

   Collect entries matching `*.class`, excluding `META-INF/**`,
   `**/package-info.class`, and `**/module-info.class`. Keep inner
   classes (`Foo$Builder.class`) — they are often the most
   important part of the API — but document them inline in the
   outer class's .md (Inner Types section), not as separate files.

2. For each outer FQCN, run javap directly against the JAR
   (include its inner classes in the same invocation):

       javap -protected -constants -cp <compiled-jar> <FQCN> '<FQCN>$Inner'

3. Write `classes/<FQCN>.md` per the format below, with a note at
   the top: `> Generated from bytecode — no Javadoc available.`
   For internal packages (`*.impl.*`, `*.internal.*`) write a
   minimal stub: `Internal implementation class. Not part of
   public API.`

4. Write `manifest.md` per the format below with `Source: javap`.

### 5. UPDATE index.md

Validate the coordinates match the expected pattern
`[a-zA-Z0-9._-]+:[a-zA-Z0-9._-]+:[a-zA-Z0-9._-]+`. They must not
contain `|`, newlines, or Markdown formatting. If validation fails,
report the error and do not write to the index.

Append one row, but only if it doesn't already exist. Use `grep -F`
with the pipe delimiters included so that e.g. version `1.17.1`
never matches an existing `1.17.10` row and dots are not treated
as regex wildcards:

    grep -qF '| <groupId>:<artifactId>:<version> |' ${CLAUDE_PLUGIN_DATA}/index.md || \
      echo '| groupId:artifactId:version | groupId/artifactId-version/ | sources/javap | YYYY-MM-DD |' \
        >> ${CLAUDE_PLUGIN_DATA}/index.md

The `>>` append is atomic for single lines on local filesystems
(POSIX guarantees for writes under PIPE_BUF).

### 6. RETURN

Output the artifact directory path.

## Error handling

- If JAR cannot be located or downloaded, report failure clearly
  and write nothing to the cache.
- If the extraction tool exits non-zero, or a javap-based
  extraction fails mid-way, `rm -rf` the entire artifact directory
  before returning the error.
- Never overwrite an existing cache entry unless called with
  `--force-refresh`.

---

## Per-class .md format

The bundled tool produces this automatically for source JARs.
Follow it manually only for the javap (COMPILED_JAR) fallback.

Each file in `classes/` follows this structure:

```markdown
# com.example.Foo

- **Package**: `com.example`
- **Type**: class (abstract)
- **Extends**: `com.example.AbstractBase`
- **Implements**: `Serializable`, `Comparable<Foo>`

> Brief Javadoc summary (first sentence or paragraph).

## Usage

Longer Javadoc description, behavioral notes, thread-safety remarks,
and any prose from the class-level Javadoc that explains how and
when to use this class. Preserve the author's intent.

​```java
// Code examples from Javadoc @example, {@code} blocks, or <pre> tags
Foo foo = new Foo.Builder()
    .setName("demo")
    .setCapacity(100)
    .build();
foo.process(List.of("a", "b"));
​```

## Constructors

### `Foo()`
Default constructor.

### `Foo(String name, int capacity)`
Creates a Foo with the given name and capacity.
- **Throws**: `IllegalArgumentException` — if capacity is negative

## Methods

### `String getName()`
Returns the name of this Foo.

### `void process(List<String> items) throws IOException`
Processes the given items.
- **Throws**: `IOException` — if an I/O error occurs

### `protected void doInternal(byte[] data)`
Hook for subclasses to customize processing.

## Constants

### `static final int MAX_SIZE = 1024`
### `static final String DEFAULT_NAME = "default"`

## Fields

### `protected int count`

## Inner Types

### `static class Foo.Builder`
> Builder for Foo instances.

#### `Builder setName(String name)`
#### `Builder setCapacity(int capacity)`
#### `Foo build()`
```

**Format rules:**

- H1 is the FQCN
- Metadata block at top: package, type keyword, extends, implements
- Javadoc summary as blockquote (first sentence or paragraph)
- **Usage section**: include the full class-level Javadoc description,
  behavioral notes, thread-safety info, and all code examples from
  `@example`, `{@code}`, or `<pre>` blocks. Omit only boilerplate
  (`@author`, `@since`, `@see` unless the `@see` target is essential
  context). This section is the primary value beyond raw signatures.
- Sections: Usage, Constructors, Methods, Constants, Fields, Inner Types
  — include only sections that have content (enums add Enum Constants,
  annotations add Elements)
- Each method as H3 with full signature in backtick code span
- Method-level Javadoc: include the summary line plus any code examples;
  for methods with substantial usage notes, include those too
- Checked exceptions listed with **Throws**: bullet
- Inner types: documented inline with their own methods as H4
- No private/package-private members, no method bodies, no imports

---

## Manifest format

```markdown
# commons-codec 1.17.1

- **Coordinates**: `commons-codec:commons-codec:1.17.1`
- **Format**: 2
- **Source**: sources
- **Source JAR**: `~/.m2/repository/commons-codec/commons-codec/1.17.1/commons-codec-1.17.1-sources.jar`
- **Extracted**: 2026-03-29
- **Classes**: 47

## Packages

### org.apache.commons.codec
Core codec interfaces and string codec utilities.
- Decoder (interface)
- Encoder (interface)
- BinaryDecoder (interface)
- BinaryEncoder (interface)
- CodecPolicy (enum)
- DecoderException
- EncoderException

### org.apache.commons.codec.binary
Base16/32/64 encoding and Hex utilities.
- Base16
- Base32
- Base64
- BinaryCodec
- Hex

### org.apache.commons.codec.digest
Message digest utilities.
- DigestUtils
- HmacUtils

### org.apache.commons.codec.net  *(internal)*
Network codec implementations.
```
