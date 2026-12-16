# Forest (`CodingOX/forest`)

## Agent skills

### Issue tracker

GitHub Issues on `CodingOX/forest` via `gh` CLI. See `docs/agents/issue-tracker.md`.

### Domain docs

Single-context layout (`GLOSSARY.md` + `docs/adr/` at repo root). See `docs/agents/domain.md`.

### Batch issue workflow

Project-level skill at `.agents/skills/forest-issue-batch/SKILL.md`: 3-issue batch workflow with locked dual-model adversarial review (`pi:cx/gpt-6.3-astra:high` vs `agy:gemini-4-carbon-high`), Herdr side-by-side auto-split & post-review auto-close (with headless fallback), and offline CI verification.
