# Minutes

Build a reliable, offline meeting recorder. Read STATUS.md first and verify its claims. The five-minute phone test and acceptance criteria are in rollout.md.

- Keep original audio, private evidence and corrections on the phone. No network, analytics, backups, or personal content in logs, Git or CI.
- Separate capture from inference. AI adapters implement domain contracts. Every generated claim needs a source interval. Ask for review when an owner, amount or date is uncertain.
- Test failure paths and investigate contradictions. Prefer the simplest implementation that passes acceptance. Authors and reviewers must be different people or agents.
- Update STATUS.md in place, append evidence and corrections to LOG.md and refresh OWNER.md at milestones. Keep significant product, privacy and publication changes under Jai's control.

For model comparisons, recognition errors or release evaluation, use the project skill [minutes-benchmark](skills/minutes-benchmark/SKILL.md).
