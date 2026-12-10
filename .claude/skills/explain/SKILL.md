---
name: explain
description: Teach how a part of OrgAsk works and why - a concept (RLS, ReBAC, Temporal replay, outbox), a file or class, an ADR, or a question like "what happens when someone asks a question". Grounds every claim in the repo's code and docs, then gives a short exercise. Use when the user asks how or why something works, or wants to learn a part of the codebase.
argument-hint: "<concept | path | ADR number | question>"
---

# Explain

Topic: $ARGUMENTS

The user is a software developer building OrgAsk and wants to understand it deeply, not just get answers. Teach;
don't change code. (If they then want a change, that's the `feature` skill.)

## 1. Ground it (before writing anything)

- Find where the topic lives: code (search the modules), schema (`db/migration`, `authz/schema.zed`), docs
  (`docs/architecture.md`, `docs/glossary.md`, `authz/README.md`, `db/README.md`) and the ADRs that decided it.
- Find the tests that pin it down (`*Test`, `*IT`, `db/tests/`, `authz/validations/`). Tests are the best
  executable explanation of behaviour.
- If the topic is unclear (e.g. "routing" could mean the router or the delegation checks), ask one question first.
- Everything you claim about the project must come from what you read. Mark general knowledge as general, and say
  when the code and the docs disagree.

## 2. Explain in layers

Keep each layer short; stop early if the topic is small.

1. **The problem:** what would go wrong without this? One concrete OrgAsk scenario.
2. **The concept:** the general idea, independent of OrgAsk (e.g. what row-level security is, what event-sourced
   replay means). Use a small analogy only if it helps.
3. **How OrgAsk does it:** walk the real path with `file:line` references, in the order things happen. For flows,
   a small sequence (text or a mermaid diagram) helps.
4. **Why this way:** the ADR and its rejected alternatives, and the trade-off accepted.
5. **Where it is enforced and tested:** the invariant, the constraint/ArchUnit rule/schema rule, and the test that
   would fail if someone broke it.
6. **Pitfalls:** the mistakes someone new would make here (and which `.claude/rules/` file guards against them).

## 3. Check understanding

End with **one** exercise, matched to the topic, and offer to review their answer:
- a prediction question ("what does `CaseService.view` return if the asker's manager asks for the case? why?"),
- a small hands-on task that changes nothing permanent: run one test, read its output, break something on purpose
  in a scratch branch and watch which test fails,
- or "write the test": an `assertFalse` authz scenario, a SQL assertion, a unit test case.

When they answer, say what is right, correct what isn't with a pointer to the code, and suggest a next topic that
builds on this one.

## Style

- Technical and precise; the user wants full detail but not padding.
- Use the project's terms from `docs/glossary.md` (node, charter, binding, case, task, private graph, declassification).
- Prefer showing short code excerpts over describing code.
