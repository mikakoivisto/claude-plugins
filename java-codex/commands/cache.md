---
description: Manage the java-codex API documentation cache
allowed-tools: Bash, Read, Write
argument-hint: "list | info <coordinates> | remove <coordinates> | stats"
---

Manage the java-codex API documentation cache.

## Input

$ARGUMENTS

## Subcommands

### list (default)

Read `${CLAUDE_PLUGIN_DATA}/index.md` and display all cached
artifacts in a readable format showing coordinates, source type,
and extraction date.

If no arguments are given, default to `list`.

### info \<coordinates\>

Read the `manifest.md` for the specified artifact and display its
full contents: metadata, packages, and class listings.

The artifact directory is at:

    ${CLAUDE_PLUGIN_DATA}/<groupId>/<artifactId>-<version>/manifest.md

### remove \<coordinates\>

Remove a cached artifact:

1. Read `${CLAUDE_PLUGIN_DATA}/index.md` and find the row
   matching the given coordinates.
2. Determine the artifact directory path from the index row.
3. Remove the artifact directory:
   `rm -rf ${CLAUDE_PLUGIN_DATA}/<path>`
4. Rewrite `index.md` without the removed row. Use `grep -vF` with
   the pipe delimiters included so that e.g. removing `1.17.1` never
   also removes a `1.17.10` row and dots are not treated as regex
   wildcards. Write to a unique temp file first, then replace:
   ```
   tmp=$(mktemp)
   grep -vF '| <groupId>:<artifactId>:<version> |' ${CLAUDE_PLUGIN_DATA}/index.md > "$tmp" && \
     mv "$tmp" ${CLAUDE_PLUGIN_DATA}/index.md
   ```
5. Report what was removed.

If the coordinates are not found in the index, report that.

### stats

Show cache statistics:

1. Read `${CLAUDE_PLUGIN_DATA}/index.md` and count artifact entries.
2. Run `du -sh ${CLAUDE_PLUGIN_DATA}/` for total disk usage.
3. Parse extraction dates from the index to find the oldest and
   newest entries.
4. Display a summary: artifact count, total size, date range.
