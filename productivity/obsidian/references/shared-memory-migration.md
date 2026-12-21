# Migrating an agent context layer

Here, **shared memory** means any compact, agent-facing Markdown context layer used across agents or sessions. It could be a team runbook, a project context index, operational notes or a personal knowledge pointer file. The pattern is not tied to one person, folder layout or agent harness.

Use this procedure when moving durable information from that context layer into an Obsidian vault.

1. **Back up source files outside the vault.** Keep the backup until pointer resolution and content checks are complete.
2. **Audit every source section and read candidate destinations.** Use `KEEP` for runtime identity and safety rules, `MIGRATE` for durable details and `AMBIGUOUS` for stale, conflicting or ownership-unclear claims. Do not classify content as duplicated from a filename or search hit alone.
3. **Map each migration to one canonical note.** Merge into an existing note when it owns the topic. Create a note only for a distinct absent topic. Preserve original dates, attribution, contradictions, confidence and verification limits.
4. **Keep sensitive material in its configured privacy boundary.** Never copy private details into a general project note to make migration easier. Keep private subtrees excluded from derived indexes when required.
5. **Write and read back the destination before removing source detail.** For partial duplicates, migrate only a cleanly separable missing fact or leave the source intact until the merge is complete.
6. **Replace migrated shared content with only a topic label, original relevant date and exact vault-relative path.** Keep runtime rules visible without recreating their long history beside them.
7. **Link new notes from configured maps and reconcile stale ownership references.** Remove circular claims that an Obsidian source note is canonical while it points back to shared memory as canonical.
8. **Verify independently.** Resolve every pointer, inspect representative notes, check privacy boundaries and test retrieval. Treat another agent's completion report as a lead to inspect, not verification.

For parallel work, partition writes by source file and new-note path. Have one coordinator edit shared destinations and maps, because concurrent read-modify-write changes to one note can overwrite each other.
