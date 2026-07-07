---
description: Show setup instructions for the java-codex plugin
disable-model-invocation: true
---

# java-codex setup

As of v0.1.4 the plugin ships a `java-api-lookup` skill that makes
Claude reach for the cache on its own — no CLAUDE.md edit is required
for autonomous use. The block below is now **optional reinforcement**;
add it if you want to state the policy explicitly or scope it to a
single project.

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

## Permissions

The java-codex agents need to read and write to the plugin data
directory. Add the following to your `~/.claude/settings.json`
under `allowedTools` to avoid repeated permission prompts:

```json
"Bash(${CLAUDE_PLUGIN_ROOT}/tools/java-codex-extract.sh *)",
"Bash(mkdir * ${CLAUDE_PLUGIN_DATA}/**)",
"Bash(cat ${CLAUDE_PLUGIN_DATA}/**)",
"Bash(ls ${CLAUDE_PLUGIN_DATA}/**)",
"Bash(rm ${CLAUDE_PLUGIN_DATA}/**)",
"Bash(rm * ${CLAUDE_PLUGIN_DATA}/**)",
"Bash(grep * ${CLAUDE_PLUGIN_DATA}/**)",
"Bash(echo * >> ${CLAUDE_PLUGIN_DATA}/**)",
"Bash(du * ${CLAUDE_PLUGIN_DATA}/**)",
"Bash(unzip * ${HOME}/.m2/repository/**)",
"Bash(unzip * ${HOME}/.gradle/caches/**)",
"Bash(jar * ${HOME}/.m2/repository/**)",
"Bash(jar * ${HOME}/.gradle/caches/**)",
"Bash(javap * ${HOME}/.m2/repository/**)",
"Bash(javap * ${HOME}/.gradle/caches/**)",
"Bash(mvn dependency:*)",
"Bash(find ${HOME}/.gradle/caches/**)",
"Bash(ls ${HOME}/.m2/repository/**)",
"Read(${HOME}/.m2/repository/**)",
"Read(${CLAUDE_PLUGIN_DATA}/**)",
"Write(${CLAUDE_PLUGIN_DATA}/**)"
```
