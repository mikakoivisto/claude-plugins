---
name: setup
description: Show setup instructions for the java-codex plugin
disable-model-invocation: true
---

# java-codex setup

Add the following block to your CLAUDE.md (project-level or global `~/.claude/CLAUDE.md`):

```markdown
## Maven API lookups (java-codex)

When you need API documentation for a Maven dependency, delegate
the lookup to the java-api-researcher agent. It maintains a
persistent cache at ${CLAUDE_PLUGIN_DATA}/ and will extract
on first use.

Do not unzip, read, or download source JARs directly — always
go through java-api-researcher.
```

This tells Claude to use the java-codex cache instead of
downloading and unzipping source JARs on every session.
