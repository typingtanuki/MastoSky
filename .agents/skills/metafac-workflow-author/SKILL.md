---
name: metafac-workflow-author
description: Compose repository-specific, team-shareable software-factory pipelines from Metafac operations.
---

# Compose a caller-owned workflow

Use this skill when a repository needs a repeatable pipeline for AI agents and teammates. Metafac is the meta-factory: its Rust operations and workflow engine are building blocks, not a default factory. Keep the finished pipeline in the target repository so it can be reviewed, versioned, and reused.

## Before composing

1. Read the target repository's instructions, build/test/lint commands, and CI gates.
2. Inspect the relevant exports in `rust/src/lib.rs` and the selected operation modules.
3. Read the [factory-building guide](../../../.metafac/metafac-docs/how-tos/build-repository-software-factory.md), [workflow references](../../../.metafac/metafac-docs/reference/workflows/), and [Rust library API](../../../.metafac/metafac-docs/reference/library-api.md).
4. Identify required tools, allowed command arguments, output limits, side effects, credentials, gates, and recovery behavior.

## Completion contract

A factory is an executable, policy-bearing pipeline—not a list of commands or a convenience alias. Do not finish by creating only a Makefile, task-runner file, or shell script that forwards commands such as `make test` to `cargo test`, `npm test`, or `gradle test`. A Makefile may be a thin entrypoint, but it is not the factory implementation or its contract.

Before calling the work complete, the repository must contain:

1. A real pipeline integrated with the repository's existing application or agent host. Keep its source and policy version-controlled; do not claim `metafac init` or the Metafac CLI runs it.
2. Named stages with a clear purpose, explicit order/branching, narrow inputs, fixed commands and arguments, bounded time/output, and concise structured outcomes. Do not expose arbitrary passthrough arguments that let each agent redefine the team's path.
3. Explicit required/optional checks and pass/fail gates. Missing tools, timeouts, and failed checks must be visible failures, never silent skips or success-shaped fallbacks.
4. A clear side-effect and authorization boundary. Keep credentials host-owned; independently authorize mutations and define inspect-before-retry behavior for uncertain external outcomes.
5. Factory-specific tests and a documented invocation. Cover success and relevant failure cases, including unavailable tools and mutation/authorization boundaries when applicable.

Prefer an existing host and its tested extension points. Do not add a new runner, dependency, or Makefile-only architecture just to make the pipeline look runnable; explain a real integration blocker rather than pretending an alias is a factory.

## Compose the shared pipeline

Construct a `metafac::workflow::WorkflowDefinition` from `WorkflowStep` values. Attach `WorkflowAction` and `WorkflowCheck` handlers, use `WorkflowTransition` for routing, and describe accepted fields with `WorkflowSchema`. Start from the compile-checked [Rust workflow example](../../../examples/workflows/compose.rs); call `run_workflow` only when the repository's host explicitly selects the graph.

Keep recurring command choices inside the factory rather than exposing a broad native CLI argument surface to each agent invocation. Use bounded operations and concise structured results where available; retain detailed logs for diagnosis instead of emitting them by default. Test success, missing tools, failing gates, and consequential side effects with injected runtimes and temporary repositories.

Actions receive validated JSON input/context and a `WorkflowActionRuntime`; they can update run metadata through its shared `WorkflowContext`. Checks return `CheckResult` and should remain decision-only. Keep each operation independently callable and import the relevant Rust module instead of copying Metafac implementations into a graph.

Do not execute work during graph construction. Keep host setup, credentials, tool selection, and consequential-operation authorization outside the graph. `WorkflowEffect` metadata describes declared effects; it does not authorize them. Event context and persisted run records are caller-supplied evidence, not proof or permission. Define cancellation, bounded execution, and recovery behavior for uncertain effects.

## Agent tools and plugins

Consult the [capability index](../../../.metafac/metafac-docs/reference/capabilities.md) to select a Rust operation. `agent_tool_contracts` describes selected tool boundaries only; `McpToolAdapter` adapts a host-selected subset and does not supply transport, dispatch, or authorization policy. Hosts must wire every exposed operation and authorize each call.

The npm API v2 is a separate JavaScript plugin boundary hosted by Rust through Node.js. Its Zod schemas and plugin entrypoints are not imports from the Rust crate. See the [plugin API](../../../.metafac/metafac-docs/reference/plugin-api.md) when authoring or consuming npm plugins.

## Validate

Run the documented factory entrypoint as well as the repository's required build/test/lint checks. A passing test suite or the presence of a Makefile does not prove the pipeline works end to end. Exercise compositions with injected operations and temporary repositories; cover success, failing gates, missing tools, and applicable side-effect boundaries without live providers or production credentials. Document the command agents should run, expected concise results, prerequisites, and recovery for failed or uncertain operations.

`metafac init` installs the packaged documentation and generic skills and adds managed agent guidance; it does not add an npm dependency or create a workflow. `metafac prime` describes trusted compatible plugins; it does not execute plugin operations or workflows. Use `metafac --version` and `metafac --help` to identify the native CLI. Reusable workflows belong to the calling application.
