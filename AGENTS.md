# Minutes engineering rules

- Preserve recordings and their sample positions. Every derived claim needs source turn IDs. Mark uncertainty. Never invent an owner.
- Keep all meeting content, including derived data and user corrections, on the phone. No network permission, uploads, telemetry, PII in logs, or backups.
- Keep the workflow dependent on interfaces. Keep native SDK objects inside adapters. Avoid work on the UI and capture threads.
- Use small commits with test evidence. An independent person or agent reviews each author's changes. Record outcomes and remaining device gates in STATE.md.
- Use fictional or appropriately licensed fixtures for testing. Never commit weights, local tooling, private recordings or keys.
- Do not design for rare or future cases nobody asked about.
