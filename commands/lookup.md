---
description: Look up Maven library API documentation from the java-codex cache
allowed-tools: Bash, Read, Task
argument-hint: Maven coordinates (groupId:artifactId:version), class name, or library name
---

Look up API documentation for a Maven library using the java-codex cache.

## Input

$ARGUMENTS

If no arguments were provided, ask the user what library or class
they want to look up.

## Instructions

Delegate this lookup to the **java-api-researcher** agent, passing
the input exactly as given. The researcher will:

1. Check the cache index at `${CLAUDE_PLUGIN_DATA}/index.md`
2. Return cached documentation on a hit
3. Extract and cache the library on a miss
4. Resolve class names to artifacts if needed

Return whatever the researcher returns. If the researcher asks for
clarification (e.g., ambiguous class name), relay that to the user.
