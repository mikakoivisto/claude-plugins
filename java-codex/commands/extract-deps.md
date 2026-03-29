---
description: Extract API documentation for all dependencies in the current project
allowed-tools: Bash, Read, Write, Task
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

Process dependencies in **batches of 10** using Task sub-agents.
Do NOT exceed 10 concurrent agents at a time — more will hit API
rate limits.

For each batch:

1. Launch up to 10 java-api-extractor Tasks in parallel, one per
   dependency
2. Wait for all tasks in the batch to complete
3. Report progress: "Batch 2/6 complete: extracted 10 dependencies"
4. Then start the next batch

If a single extraction fails, log the error and continue with the
remaining dependencies. Do not abort the entire run.

**Batching example** for 25 dependencies:
- Batch 1: deps 1-10 (10 parallel tasks)
- Batch 2: deps 11-20 (10 parallel tasks)
- Batch 3: deps 21-25 (5 tasks)

### 5. Report summary

When finished, report:
- Total dependencies found
- Already cached (skipped)
- Newly extracted
- Failed (with error details)
