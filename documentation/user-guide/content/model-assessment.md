# Model assessment

> **When to use this:** you have several local or remote models and need to know
> which one to route each kind of coding task to on *this* machine. `/assess`
> runs the same reference project through a model, scores the result with
> deterministic checks, and records what it cost.

The benchmark asset is `java-ref`: a small Java 17 Maven ledger library with
seven tasks across four tiers.

| Tier | Task | What it exercises |
|------|------|-------------------|
| simple | `simple-fix-divide` | locate and fix a failing unit test |
| simple | `simple-rename` | rename a method across every caller |
| normal | `normal-balance-at` | add a feature with new tests |
| normal | `normal-transfer` | atomic two-account transfer with validation |
| complex | `complex-statement-order` | diagnose a reported running-balance bug |
| complex | `complex-multicurrency` | multi-file API design with exchange rates |
| expert | `expert-store` | extract a storage layer and a CLI command |

Each task starts from a fresh copy of the project and runs in an isolated NARU
session. A task is worth 100 points: compile, the project's own tests, hidden
acceptance tests, untouched tests/`pom.xml`, and a task-specific check (new
tests, minimal change, renamed call sites). A model that changes nothing cannot
collect the hygiene points: they are scaled by hidden-test progress.

## Commands

```text
/assess list                         # assets, tasks, tiers and wall-clock caps
/assess run <provider/model>         # one model, one asset
/assess sweep <model>[,<model>...]   # several models, same tasks, then compare
/assess report [last|<runId>]        # per-check detail for a finished run
/assess runs                         # past runs, newest first
```

`run` and `sweep` share these options:

| Option | Effect |
|--------|--------|
| `--tier=simple\|normal\|complex\|expert` | narrow the tasks |
| `--task=<id>[,<id>...]` | pick exact tasks |
| `--timeout-scale=<x>` | multiply every tier's wall-clock cap; slow local models need `2`–`3` |
| `--thinking=on\|off` | force reasoning on or off for this run |
| `--max-steps=<n>` | bound tool rounds per turn (default 60) |
| `--keep` | keep the work directory for inspection |

## Reading a sweep

A sweep prints each run, then one comparison table and the winner per tier:

```text
sweep: 3 model(s), 7 task(s), asset java-ref
tasks: 1 simple-fix-divide, 2 simple-rename, ...
model                    score     perfect  time     tokens in/out    per-task
ollama/fast:14b          610/700   4/7      22m      420k/18k         100 100 100 50 60 100 100
ollama/deep:27b          700/700   7/7      1h04m    980k/44k         100 100 100 100 100 100 100
...

best by tier (score share, then wall time):
  simple   ollama/fast:14b    200/200   2 task(s) in 4m
  normal   ollama/deep:27b    200/200   2 task(s) in 18m
  complex  ollama/deep:27b    200/200   2 task(s) in 26m
  expert   ollama/deep:27b    100/100   1 task(s) in 16m
  overall  ollama/deep:27b    700/700   7 task(s) in 1h04m
```

Use the tier winners as a routing policy: a fast small model for renames and
single-file fixes, a stronger model for multi-file features and diagnosis. The
`tokens in/out` columns expose the other half of the trade-off — a model that
scores the same but reads three times as much is usually the slower choice in a
real session.

## Measured example

On a 128 GB RAM / 32-core workstation with an RTX 3060 (12 GB), about 23 GB
of RAM was free with an IDE and browser running. Two locally installed models
were compared with `--thinking=on|off --timeout-scale=2`:

| | `qwen3.6:35b` | `qwen3.8:latest` |
|---|---|---|
| Architecture | MoE 35.5B (8/256 experts) | dense 27.3B |
| Residency | ~5 GB, 95% GPU | ~19 GB, 25% GPU |
| Score, thinking off | 627/700 (5/7) | 667/700 (6/7) |
| Score, thinking on | 7/7 | 7/7 |
| Full-suite time | ~20 min off / ~21 min on | ~59 min off / ~62 min on |
| Prompt / completion tokens (off) | ~1.32M / 30k | ~585k / 15k |

Both pass every task with thinking enabled. `qwen3.6:35b` is roughly three
times faster because only a small fraction of its experts run per token;
`qwen3.8` reads and writes far fewer tokens, so it is the better choice when
context or token budget matters more than latency. The edge-case bug
(`simple-fix-divide`, which requires rounding negative amounts half away from
zero) is the clearest example of why thinking should be left **on** for
diagnosis work: with it off, `qwen3.6` scored 27/100 and `qwen3.8` 67/100; with
it on, both scored 100/100.

On this machine the practical default is `qwen3.6:35b` for interactive coding,
and `qwen3.8:latest` as a second opinion or for long-context work. Keep the
model resident between turns:

```text
/set ollama.keepAlive=30m
/assess sweep ollama/qwen3.6:35b,ollama/qwen3.8:latest \
  --task=simple-fix-divide,normal-transfer,expert-store \
  --thinking=on --timeout-scale=2
```

## Local-model knobs that matter

Before assessing a local model, give it a realistic window:

```text
/set ollama.numCtx=65536
/set ollama.keepAlive=30m
```

`ollama.numCtx` is used when the selected registration does not set
`contextLength`; raising it costs KV-cache RAM. `ollama.keepAlive` stops Ollama
from evicting an 18 GB model after five idle minutes, so consecutive tasks do
not pay the load time again. See
[session settings](session-settings.md#4-ollama-local-model-request-knobs).

Assessment needs no network (the reference project builds with Maven offline)
and never asks a question: if the model tries to ask one, the probe refuses so
the run cannot hang.
