# Thinking control

> **When to use this:** you want to see or change how much a model reasons —
> per task, for a session, or as a model default — without learning each
> provider's private field names. You type one portable setting (`off`, `high`,
> `budget:8192`, ...); NARU maps it to the selected model's capability and shows
> when a provider could only approximate or ignore what you asked for.
>
> The provider matrix and capability grammar live in
> [thinking-control-mapping.md](../../thinking-control-mapping.md). This guide
> shows the console, the desktop control, and how to add a new model row without
> a release.

---

## Table of contents

- [1. The portable setting](#1-the-portable-setting)
- [2. Console: `/thinking`](#2-console-thinking)
- [3. Console: policy](#3-console-policy)
- [4. Child tasks: `/start --thinking=...`](#4-child-tasks-start---thinking)
- [5. Register a model with a declared capability](#5-register-a-model-with-a-declared-capability)
- [6. Desktop control states](#6-desktop-control-states)
- [7. Add a model without a release](#7-add-a-model-without-a-release)

---

## 1. The portable setting

The same grammar works in `/thinking`, `/start --thinking=...`, a registration's
`--thinking-default=...`, and configuration:

```text
default | off | auto
minimal | low | medium | high | max
budget:<tokens>
native:<value> | native:effort=<value> | native:mode=<value>
```

- `default` sends nothing and follows the model's default.
- `off` asks for no thinking where the model can disable it.
- `minimal..max` are NARU ranks; a model whose capability is a ladder maps them
  to its own levels (exact when the name matches, approximate otherwise).
- `budget:<tokens>` is a token budget for budget-capable models, or a nearest
  level for ladder models.
- `native:` is validated against the model's declared native modes/levels; an
  unknown native value is an input error, not something silently guessed.

A bare number is rejected — write `budget:8192`.

## 2. Console: `/thinking`

With no argument, `/thinking` prints the requested setting, its source, the
model capability that resolved it, the effective request, exactness, policy,
allowed values and any warnings.

```text
$ /thinking
thinking: default
  source     : none
  capability : optional, default (on), thinking=none, depth=ladder(minimal,low,medium,high), scope=thinking (preset (as of 2026-12-06))
  effective  : thinking=nothing (exact), depth=nothing (exact)
  exactness  : thinking=exact, depth=exact
  policy     : lenient (default)
  allowed    : default, off, auto, minimal, low, medium, high, max, budget:<tokens>, native:minimal, native:low, native:medium, native:high
```

Here the selected model is `openai/gpt-5`, whose preset is an effort ladder.
The `capability` line names where that shape came from — a preset with its
`asOf` date, `registration`, `autodetect`, or `fallback`.

Setting a value stores it in the task environment and shows the effective
request immediately:

```text
$ /thinking high
Thinking set to 'high'; effective request: thinking=nothing (exact), depth=high (exact)
```

`/thinking --session high` stores the session default; `/thinking --reset` clears
the task override and returns to the session/model default. Coercions and
approximations appear as `warning:` lines under the command, and
`/thinking --policy=strict` turns those warnings into refusals.

## 3. Console: policy

Policy controls whether an imperfect match is accepted with a warning or
refused:

- `lenient` (default): store the setting, record every coercion/ignored axis as
  a warning.
- `strict`: refuse a value that cannot be honoured and keep the stored value
  unchanged.

Policy can be set per task, per session, or globally, and the output names the
effective source:

```text
$ /thinking --policy=strict
thinking: high
  source     : task
  capability : optional, default (on), thinking=none, depth=ladder(minimal,low,medium,high), scope=thinking (preset (as of 2026-12-06))
  effective  : thinking=nothing (exact), depth=high (exact)
  exactness  : thinking=exact, depth=exact
  policy     : strict (task)
  allowed    : default, off, auto, minimal, low, medium, high, max, budget:<tokens>, native:minimal, native:low, native:medium, native:high
```

Other scopes are `--session --policy=strict` and `--global --policy=strict`.
The desktop control includes `policy: strict` in its tooltip when strict policy
is active.

## 4. Child tasks: `/start --thinking=...`

`/start --thinking=<setting> <routine>` sets the child task's thinking
independently of the parent. The same grammar is accepted; `default` revokes an
inherited thinking value. `--explain` resolves the spawn policy and prints its
provenance without starting anything:

```text
$ /start --thinking=off --explain
spawn policy for this target:
  strategy=none (default)
  tags=[]
  skills=[]
  exclusions=[]
  env=model.thinking="off" (flag)
```

Without `--explain`, the child is created with that `model.thinking` env seed in
its provenance.

## 5. Register a model with a declared capability

When a provider cannot be probed or its preset is not precise enough, declare
the adapter capability on the local registration. The explicit declaration wins
over provider autodetection and over the preset table:

```text
$ /model add local --provider=ollama --model=qwen3:32b --thinking-capability="toggle;depth=ladder:low,medium,high:medium" --thinking-default=medium
registration 'local' created (provider=ollama)
```

The capability grammar is:

```text
none | toggle | modes:a,b[:default] | ladder:a,b,c[:default] | budget:min-max[:default][:dynamic]
```

followed by optional `;` modifiers such as `reasoning=optional`,
`thinks-by-default`, `can-disable`, `scope=whole`, `none-is-off`, `wire=...`
and `map=minimal=low,low=medium,max=high`. `--thinking-default=...` sets the
model-level default portable setting (for example `medium`, `off` or `auto`).

View the effective capability and its source with:

```text
$ /model show
Model : openai/gpt-5
Thinking capability : optional, default (on), thinking=none, depth=ladder(minimal,low,medium,high), scope=thinking (preset (as of 2026-12-06))
```

## 6. Desktop control states

The desktop `ThinkingControl` is one row driven by the same lookup and
resolution path as `/thinking`. Its parts are:

- a **source chip** (`task`, `session`, `model default`, `none`);
- the **stop selector**: `default (on)` or `default (off)`, `off`, `auto`, and
  the fixed ranks `minimal` … `max`;
- the optional **budget field** and **native selector**, whose group headers are
  `-- thinking modes --` and `-- effort / depth levels --`;
- the **effective request** label (for example
  `thinking=nothing (exact), depth=high (exact)`);
- a per-axis **exactness** label (`thinking: approximate`, `depth: coerced`, or
  both joined by ` ·`, omitted when both axes are exact);
- a warning/status line; its tooltip carries the full resolution summary and,
  under strict policy, `policy: strict`.

For the declared sample
`toggle;depth=ladder:low,medium,high:medium;reasoning=optional;thinks-by-default`,
the stop labels are:

| Stop | Shown as | Why |
|---|---|---|
| default | `default (on)` | `--thinks-by-default` is set |
| off | `off` | toggle can disable |
| auto | `auto (ignored)` | no adaptive mode or dynamic budget; selecting it warns |
| minimal | `minimal (approximate)` | mapped to the nearest reported level |
| low / medium / high | `low`, `medium`, `high` | exact reported levels |
| max | `max (approximate)` | mapped to the nearest reported level |

The native selector shows a count placeholder such as `native:(3)` and, in the
grouped list, `native:low`, `native:medium`, `native:high`. With
`scope=thinking` (the default), selecting `off` disables the budget field and
native selector because depth applies only while thinking is on; a
`scope=whole` depth axis stays enabled.

An ignored stop such as `auto (ignored)` is not accepted: selecting it restores
the stored setting and shows `this model cannot honor 'auto'`. Under strict
policy a coerced choice is likewise refused and the stored setting stays
unchanged.

## 7. Add a model without a release

Provider facts can change without a NARU release. Add or override a row in a
preset file instead of rebuilding:

```text
.naru/local/config/thinking-presets.tson   # this project, private (gitignored)
.naru/config/thinking-presets.tson         # this project, public (checked in)
~/.naru/local/config/thinking-presets.tson # your projects, private
~/.naru/config/thinking-presets.tson       # your projects, public
```

Rows are TSON objects in a `presets` array, matched by provider and model glob
(the last matching row wins; an explicit registration
`--thinking-capability` still wins over the file):

```tson
{
  presets: [
    {
      provider: "llamacpp",
      model: "my-new-model*",
      capability: "toggle;depth=ladder:low,medium,high:medium;reasoning=optional",
      wire: "chat-template-reasoning-effort",
      asOf: "2026-12-25"
    }
  ]
}
```

- `capability` uses the declaration grammar from §5 (the legacy alias
  `thinking` is also accepted).
- `wire` chooses the request dialect for OpenAI-compatible shapes: `openai`,
  `openrouter`, `qwen`, `deepseek`, `xai`, `kimi`, `chat-template-thinking`,
  `chat-template-enable-thinking`, `chat-template-reasoning-effort`, or `none`.
  Leave it unset to use the provider's default wire discovery.
- `asOf` should be the `YYYY-MM-DD` date you verified the row; `/thinking` and
  `/model show` print it and warn when a preset is stale.

Save the file and run `/thinking` or `/model show`. Invalid rows are never fatal:
the file still loads the valid rows, and `/thinking`/`/model show` print a
`warning: preset file <path> row ...` line naming the problem.
