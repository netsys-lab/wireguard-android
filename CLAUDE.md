## Architecture: two layers and a bridge

- **Go core**: `tunnel/tools/libwg-go/wireguard-go/` (submodule, netsys-lab fork, branch `integration`). Device, flows, SCION path policy and translation. It may be a junction/symlink to a separate clone; commit core changes in that repo.
- **App**: `ui/` (Kotlin UI) on top of `tunnel/src/main/java/` (Java backend API and config).
- **Bridge**: `GoBackend.java` (`native wgX`) -> `tunnel/tools/libwg-go/jni.c` (`Java_..._GoBackend_wgX`) -> `tunnel/tools/libwg-go/api-android.go` (`//export wgX`) -> Go core. Changing a bridge signature means changing all three files.

For questions about structure or cross-layer impact, use graphify query/path/callers before reading files; open only the files the graph points to.

- Add `--graph graphify-out/merged-graph.json` to those commands for anything touching the Go core or the bridge. The default `graph.json` can lack the core and has no bridge edges.
- Git hooks refresh both graphs in the background after a commit, checkout, merge or rebase (set up once per machine: `graphify hook install`, then `python scripts/graphify_refresh.py --install-hooks`). For uncommitted core or bridge edits, run `python scripts/graphify_refresh.py` first (local, no LLM).
- UI code calls the `Backend` interface, not `GoBackend`. `callers` stops there; use `path` to cross it.
- "No path" is not proof of no link. Check the source before relying on it.

## graphify

This project has a knowledge graph at graphify-out/ with god nodes, community structure, and cross-file relationships.

Rules:
- When graphify-out/graph.json exists, use the graph before your first grep, search or source-file read for a codebase question, and put this rule in every subagent prompt that explores code. For a precise structural lookup, run a terse `file:line` command — `graphify def NAME`, `graphify callers NAME` / `graphify callees NAME` (add `--depth 3` for callers of callers), `graphify chain FROM TO`, `graphify importers FILE`, `graphify tests NAME`, or `graphify outline FILE`; `callers` already cross-checks with rg, so do not grep again to confirm. Use `graphify query "<question>"` for a broad question about how a feature spans files. Read raw files only for the lines these commands point to. Use `graphify path "<A>" "<B>"` for relationships and `graphify explain "<concept>"` for focused concepts. When the answer is under a Markdown heading, `graphify section "<heading>"` prints that section's text, so the .md need not be opened. These return a scoped subgraph, usually much smaller than GRAPH_REPORT.md or raw grep output.
- If graphify-out/wiki/index.md exists, use it for broad navigation instead of raw source browsing.
- Read graphify-out/GRAPH_REPORT.md only for broad architecture review or when query/path/explain do not surface enough context.
- After modifying code, run `graphify update .` to keep the graph current (AST-only, no API cost).
- A committed graphify-out/graph.json is rewritten whole on every build, so a large diff to it in a pull request is expected. Do not flag it as churn or suggest skipping the graph rebuild or its hooks.
