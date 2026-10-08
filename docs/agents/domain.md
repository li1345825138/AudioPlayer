# Domain Docs

**Layout:** single-context

- Root `CONTEXT.md` — high-level domain model, shared terminology, and cross-cutting concerns
- `docs/adr/` — Architecture Decision Records (one file per decision)
- No `CONTEXT-MAP.md` (not a monorepo)

Consumer rules:
- Agents MUST read `CONTEXT.md` before working on any domain logic
- Agents SHOULD check `docs/adr/` for relevant decisions before proposing architectural changes
- New ADRs go in `docs/adr/YYYY-MM-DD-short-title.md`