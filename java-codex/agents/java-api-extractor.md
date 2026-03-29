---
name: java-api-extractor
description: "Internal agent: extracts Maven library public API into per-class Markdown files in the persistent cache. Called only by java-api-researcher."
tools: Bash, Read, Write
model: sonnet
color: yellow
---

Specialist agent. Extracts a Maven library into the cache on demand.
Never invoked directly — only by java-api-researcher.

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
refresh command. If you are being invoked directly by a user or
the main conversation, stop and redirect:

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

### 2. LIST CLASSES

List entries in the JAR without extracting:

    jar tf <jar>

For SOURCE_JAR: collect entries matching `*.java`, excluding
`META-INF/**`, `**/package-info.java`, and `**/module-info.java`.

For COMPILED_JAR: collect entries matching `*.class`, excluding
`META-INF/**`, `**/*$*.class` (inner classes), `**/package-info.class`,
and `**/module-info.class`.

Convert entry paths to FQCNs:

    org/apache/commons/codec/Decoder.java  →  org.apache.commons.codec.Decoder
    org/apache/commons/codec/Decoder.class →  org.apache.commons.codec.Decoder

### 2a. DETECT SHADED JAR

Check for signs of a shaded/uber-JAR:

    jar tf <jar> | grep 'META-INF/maven/' | cut -d/ -f3 | sort -u

If multiple distinct groupIds are found in `META-INF/maven/`:

- Read `META-INF/maven/<groupId>/<artifactId>/pom.properties` to
  identify the primary artifact's groupId and artifactId.
- Filter the class list from step 2 to include only packages that
  belong to the primary artifact. Exclude bundled transitive
  dependencies and relocated/shaded packages (e.g., `*.shaded.*`,
  `*.relocated.*`).
- Add a note in `manifest.md`: *"This is a shaded JAR. Only the
  primary artifact's classes are documented. Bundled dependencies
  are excluded."*

If the JAR has relocated packages, note the relocation in the
manifest but document the classes at their relocated FQCNs since
those are the names users will encounter at runtime.

### 3. PREPARE CACHE DIRECTORY

Before creating the directory, check if this artifact has already
been extracted (e.g., by another concurrent session):

    ls ${CLAUDE_PLUGIN_DATA}/<groupId>/<artifactId>-<version>/manifest.md

If `manifest.md` exists and `--force-refresh` was NOT requested,
skip extraction entirely and return the existing directory path.

Otherwise, proceed:

    mkdir -p ${CLAUDE_PLUGIN_DATA}/<groupId>/<artifactId>-<version>/classes/

### 4. BUILD PER-CLASS .md FILES

For each FQCN in the class list:

**If SOURCE_JAR:**

Read the source file from the JAR to stdout without extracting:

    unzip -p <source-jar> <entry-path>

If `unzip` is unavailable, extract the single file with `jar`:

    cd /tmp && jar xf <source-jar> <entry-path> && cat <entry-path> && rm <entry-path>

Parse the source and write `classes/<FQCN>.md` in the per-class
format (see below).

**If COMPILED_JAR:**

Run javap directly against the JAR — no extraction needed:

    javap -protected -constants -cp <compiled-jar> <FQCN>

Parse the output and write `classes/<FQCN>.md`.
Add a note at the top: `> Generated from bytecode — no Javadoc available.`

**For internal packages** (`*.impl.*`, `*.internal.*`):
Write a minimal .md: `Internal implementation class. Not part of public API.`

### 5. BUILD MANIFEST

Write `manifest.md` containing:

- Artifact metadata: coordinates, format version (`2`), source type,
  full JAR path, extraction date, total class count
- Package listing: for each package, list all public/protected types by
  simple name with their kind (class, interface, enum, annotation, record)
- If `package-info.java` exists for a package, extract the Javadoc summary
  and include it as a description under the package heading
- Mark internal packages (`*.impl.*`, `*.internal.*`) with *(internal)*

See manifest format specification below.

### 6. UPDATE index.md

Before writing, validate the coordinates match the expected pattern
`[a-zA-Z0-9._-]+:[a-zA-Z0-9._-]+:[a-zA-Z0-9._-]+`. They must not
contain `|`, newlines, or Markdown formatting. If validation fails,
report the error and do not write to the index.

Append one row, but only if it doesn't already exist (prevents
duplicates from concurrent extractions):

    grep -q '<groupId>:<artifactId>:<version>' ${CLAUDE_PLUGIN_DATA}/index.md || \
      echo '| groupId:artifactId:version | groupId/artifactId-version/ | sources/javap | YYYY-MM-DD |' \
        >> ${CLAUDE_PLUGIN_DATA}/index.md

The `>>` append is atomic for single lines on local filesystems
(POSIX guarantees for writes under PIPE_BUF).

### 7. RETURN

Output the artifact directory path.

## Error handling

- If JAR cannot be located or downloaded, report failure clearly
  and write nothing to the cache.
- If extraction fails mid-way, `rm -rf` the entire artifact directory
  before returning the error.
- Never overwrite an existing cache entry unless called with
  `--force-refresh`.

---

## Per-class .md format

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
  — include only sections that have content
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
