# claude-plugins

Claude Code plugins by Mika Koivisto.

## Plugins

### java-codex

Gives Claude fast, token-efficient access to any Maven/Gradle library
API. Extracts the public API surface once into per-class Markdown
summaries, cached permanently across sessions and projects.

Instead of downloading and reading raw `.java` source files every
session, Claude gets a compact API summary — the right level of
detail to write correct code, at a fraction of the token cost.

See [java-codex/README.md](java-codex/README.md) for full
documentation.

## Installation

### 1. Add the marketplace

```
/plugin marketplace add mikakoivisto/claude-plugins
```

### 2. Install a plugin

```
/plugin install java-codex@mikakoivisto
```

## License

MIT
