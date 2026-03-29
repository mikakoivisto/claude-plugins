---
description: Extract API documentation for all dependencies in the current project
allowed-tools: Bash, Read, Task
argument-hint: Optional scope filter (e.g., compile, runtime)
---

Pre-populate the java-codex cache with API documentation for every
dependency in the current project. Run this once on a new project
so that all subsequent lookups are instant cache hits.

## Input

$ARGUMENTS

If a scope filter is given (e.g., `compile`, `runtime`), only
extract dependencies in that scope. Otherwise extract all scopes.

## Instructions

### 1. Detect build tool

Check for `pom.xml` in the working directory. If not found, check
for `build.gradle` or `build.gradle.kts`.

If neither exists, tell the user this command must be run from a
project root that has a Maven or Gradle build file.

### 2. Get dependency list

**Maven:**

    mvn dependency:tree -DoutputType=text

Parse the output to extract `groupId:artifactId:version` for each
dependency. If a scope filter was given, only include dependencies
matching that scope.

**Gradle:**

    ./gradlew dependencies --configuration runtimeClasspath

Parse the output to extract `groupId:artifactId:version` triples.
If a scope filter was given, map it to a Gradle configuration
(e.g., `compile` → `compileClasspath`, `runtime` → `runtimeClasspath`).

### 3. Check cache index

Read `${CLAUDE_PLUGIN_DATA}/index.md` and identify which
dependencies are already cached.

### 4. Extract missing dependencies

For each dependency NOT already in the cache, invoke
**java-api-extractor** with the coordinates.

Report progress as you go: "Extracting commons-codec:commons-codec:1.17.1 (3/24)..."

### 5. Report summary

When finished, report:
- Total dependencies found
- Already cached (skipped)
- Newly extracted
- Failed (with error details)
