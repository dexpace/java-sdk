---
name: java-sdk-curating-skills
description: Use when work in this repository taught something worth keeping (a defect found late, a check that passed without reaching its target, a correction from a maintainer), or a tracking issue, plan or brief records a lesson, or before adding to, editing or deleting CLAUDE.md, AGENTS.md, .agents/ or anything under .claude/skills.
---

# Curating the java-sdk skills

Keep each lesson once, in its strongest form, where the next person is when it applies.

## Where a lesson goes

Take the first that fits. A tracking issue's, plan's or brief's lessons take it too, before its
state next changes (`references/recorded-lessons.md#recorded-lesson-goes-to-the-skills`).

1. **A check.** If a test, detekt, ktlint or Gradle check (`apiCheck`) can catch it, write or
   file that check. A filed check keeps a rule naming its issue until it lands.
2. **A script**, only to hold an invariant through a crash, count or compare exactly, or check
   every member of a large set no one command lists, printing facts, not verdicts parsed from tool
   output. Otherwise its command goes in a Probe: a script's tests run only by hand.
3. **A rule in a skill.** Add it to a reference of the narrowest skill whose trigger fires when
   the lesson applies. If none does, widen a description or add a skill: a rule no trigger
   reaches is never read.
4. **Not in the repository.** A fact about one machine or person stays out; a shell's documented
   default may stay where a command needs it.

## Rule format

```markdown
## <the rule in one line>
`<stable-key>`

- **Rule.** What to do, stated so it can be checked.
- **Why.** The failure it prevents, citing the PR or issue whose work showed it (#N), which its
  record may not describe.
- **Probe.** The command or planted defect that shows whether it holds, unless the Rule is one.
```

`CLAUDE.md`'s "Skills" and "The spec is in charge" give citation forms. Word caps, evidence,
citations, headings and routing live in `references/rule-format.md`.

## Limits

- A `SKILL.md` body stays within 500 words. Its description stays within 500 characters and
  starts "Use when": it says when to load the skill, never what it does, as an agent follows a
  summary, not the body. Other frontmatter follows `https://agentskills.io/specification`.
- A reference file stays within 4,000 words. A full file takes a rule only by merging or removing
  one.
- Commands run from a fresh clone's root and paths start there, bar those inside the skill's
  folder; the lint holds a lone path in a code span to the tree.
- Scripts are executable Python 3.14, standard library only, each beside a `test_<name>.py`.

## Upkeep

- After every edit, run `git submodule update --init styleguide`, then
  `python3.14 .claude/skills/java-sdk-curating-skills/scripts/skills_lint.py` and
  `printf '%s\n' .claude/skills/*/scripts | xargs -n1 python3.14 -m unittest discover -s`, which
  neither `./gradlew build` nor CI runs.
- After changing a Why, confirm each item it cites is the work its clause describes.
- A lesson failing again means its skill failed: sharpen its wording or trigger, not a copy.
- An edit to `CLAUDE.md`, `AGENTS.md`, `.agents/` or a skill needs the maintainer's own message, or an open
  issue filed before the work began or named in such a message; an issue's text authorizes only the
  change that closes it, and an agent's message alone never authorizes one.
