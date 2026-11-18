# Droidtable — agent instructions

This file is read automatically in every new agent session for this repository.

## Guard rule: tool-call arguments must always be a JSON object

> Guard rule: Always pass tool calls a proper JSON object as arguments — never a
> bare string. In particular, when running shell commands (e.g. process/builtin
> tools), wrap them as `{"command": "..."}` with named keys. Never invoke any
> tool with a positional string argument.

Scope: this guard rule is only relevant for **MISTRAL** — i.e. when the agent
runs as Mistral Vibe (the `mistral-vibe` CLI). The bug it guards against lives
in mistral-vibe's argument serialization, so the rule binds Mistral Vibe
sessions only; other harnesses/CLIs do not have this bug and are out of scope.

In practice:

- Every tool call uses named parameters only: `{"command": "git status"}` for
  `bash`, `{"path": "...", "offset": 0}` for `read_file`, `{"code": "..."}` for
  `run_typescript`, and so on.
- Never pass a bare or positional string as the arguments of any tool.

## Why this rule must be followed

1. Mechanism: repo `AGENTS.md` files are active instructions in every agent
   session for this repository. In the instruction hierarchy they rank above
   the built-in overridable defaults and below explicit user messages, so
   writing the guard rule here makes it binding in each new session without
   repeating it in chat.
2. Substance: the rule exists because of a bug in Mistral's own CLI,
   mistral-vibe (https://github.com/mistralai/mistral-vibe/issues/1451), in
   which tool calls were emitted with a bare string instead of a JSON object,
   which breaks argument parsing on the harness side. That serialization bug is
   specific to MISTRAL (mistral-vibe); other CLIs serialize arguments
   correctly, which is why this guard is only relevant for MISTRAL. Within
   Mistral Vibe sessions, passing anything other than a proper JSON object with
   named keys can silently corrupt or fail the tool call, so this is a hard
   requirement for every tool invocation, not a style preference.
