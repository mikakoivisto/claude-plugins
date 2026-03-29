---
description: Re-extract a cached Maven library to update its API documentation
allowed-tools: Bash, Read, Task
argument-hint: Maven coordinates (groupId:artifactId:version) or --all
---

Re-extract a Maven library into the java-codex cache, replacing
the existing cached documentation.

## Input

$ARGUMENTS

## Instructions

1. Read the cache index at `${CLAUDE_PLUGIN_DATA}/index.md`.

2. If the argument is `--all`:
   - For every artifact listed in the index, invoke **java-api-extractor**
     with `--force-refresh` and the artifact's coordinates.
   - Report how many artifacts were refreshed.

3. If specific coordinates are given (e.g., `commons-codec:commons-codec:1.17.1`):
   - If the artifact exists in the index, invoke **java-api-extractor**
     with `--force-refresh` and the coordinates.
   - If the artifact is not in the index, invoke **java-api-extractor**
     normally (this is equivalent to a fresh extraction).
   - Report the result.

4. If no arguments were provided, ask the user which artifact to refresh.
