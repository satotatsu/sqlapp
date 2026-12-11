# CLAUDE.md

Instructions for Claude Code. The shared rules for every AI agent live in
`AGENTS.md`; this file only imports them and adds Claude-specific notes.

@AGENTS.md

## Claude-specific notes

- Also read the nearest module `AGENTS.md` (for example `sqlapp-core/AGENTS.md`)
  when working inside a module; Claude Code does not load those automatically.
- Read `docs/development/design-principles.md` before changing behavior. It
  records agreed decisions and the compatibility policy before 1.0.
- Use `docs/development/ai-guide.md` for reading order and the implementation and
  test map.
- Skills: `.agents/skills/` is the source. `.claude/skills/` holds copies for
  Claude Code; when a skill changes, update both copies in the same change.
