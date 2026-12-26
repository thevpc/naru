# Model registrations

> **When to use this:** you want to *register* a model — bind a provider (gemini,
> ollama, an OpenAI-compatible server, ...) to an identity you choose, with its own
> API key (yours, a teammate's, a different project's), its own URL, and its own
> default parameters. Registering the same provider several times under different
> names is the point: `personal` and `work` can both be Gemini, with different keys,
> and they never step on each other.
>
> If you only ever run one local Ollama with default settings, you never need this —
> the built-in providers already show up in `/model list`.

---

## Table of contents

- [1. Available vs registered](#1-available-vs-registered)
- [2. Quick start: two keys for one provider](#2-quick-start-two-keys-for-one-provider)
- [3. Addressing and identity](#3-addressing-and-identity)
- [4. The `/model` directive](#4-the-model-directive)
- [5. Storage and visibility](#5-storage-and-visibility)
- [6. Config resolution order](#6-config-resolution-order)
- [7. Per-registration parameters](#7-per-registration-parameters)
- [8. Wire types: `openai`, `anthropic`, `gemini`](#8-wire-types-openai-anthropic-gemini)
- [9. Availability, probing, and listings](#9-availability-probing-and-listings)
- [10. What was removed, and what replaces it](#10-what-was-removed-and-what-replaces-it)
- [11. Provider API: `type()` and `newInstance()`](#11-provider-api-type-and-newinstance)
- [12. In the desktop: Settings → Models & providers](#12-in-the-desktop-settings--models--providers)
- [13. Recap](#13-recap)

---

## 1. Available vs registered

Two different questions, two different things:

| Term | Meaning | Where it comes from |
|------|---------|---------------------|
| **Available model** | A model NARU can actually call *right now*: enumerated by a reachable provider, with a usable API key | The catalog: `/model list` |
| **Registration** | A named entry you created: "this provider type, addressed as `<id>`, with *this* key/URL/parameters" | `.naru/config/registrations.tson`: `/model registered` |

A registration *creates* available models: once you register `personal` on the
gemini provider, every model gemini reports appears a second time as
`personal/<model>` — callable with `personal`'s key, accounted separately, and
independent of the plain `gemini/<model>` entry (which keeps using `gemini.apiKey`
or `GEMINI_API_KEY`).

Names are **instance ids**, not provider types. The provider *type* is what the
registration points at; it stays reachable for type-scoped behaviour
(`--provider=gemini` matches the base provider and all of its registrations).

## 2. Quick start: two keys for one provider

`GEMINI_KEY_A` and `GEMINI_KEY_B` are already exported in the environment:

```text
/model add personal --provider=gemini --apiKey=$GEMINI_KEY_A --temperature=0.2
/model add work     --provider=gemini --apiKey=$GEMINI_KEY_B
/model registered
```

```text
Registrations: 2
  personal  gemini  models=auto  temperature=0.2  apiKey=$GEMINI_KEY_A
  work      gemini  models=auto  apiKey=$GEMINI_KEY_B
```

```text
/model list
```

```text
  (*)[01] personal/gemini-3.8-flash (gemini) [1M]
      [02] work/gemini-3.8-flash (gemini) [1M]
      [03] gemini/gemini-3.8-flash [1M]
      ...
```

```text
/model use personal/gemini-3.8-flash
/model use work/gemini-3.8-flash
```

Each `/model use` switches to a different key without touching any config file.

A registration that pins one model:

```text
/model add fast --provider=gemini --model=gemini-3.8-flash --apiKey=$GEMINI_KEY_A
/model use fast            ← bare id works: the registration pins a single model
```

## 3. Addressing and identity

A model key is always `<instance id>/<model id>` — two segments, no exceptions:

| Key | Instance id | Provider type | API key used |
|-----|-------------|---------------|--------------|
| `gemini/gemini-3.8-flash` | `gemini` (built-in) | `gemini` | `gemini.apiKey` → `GEMINI_API_KEY` |
| `personal/gemini-3.8-flash` | `personal` (registration) | `gemini` | registration's key → `$GEMINI_KEY_A` |
| `cpt/gpt-4o` | `cpt` (registration) | `openai` | registration's key → `OPENAI_API_KEY` |
| `litellm/qwen3-32b` | `litellm` (registration) | `custom` (protocol `openai`) | registration's key |
| `gpu/llama3.1:8b` | `gpu` (registration) | `ollama` | registration's `url` |

Selection accepts, in this order:

1. a registration id (`fast`) — when it pins a single model, otherwise an error
   listing that registration's models;
2. a full key (`personal/gemini-3.8-flash`);
3. a bare model id (`gemini-3.8-flash`) — first match in the catalog;
4. a positional index from the last `/model list`.

## 4. The `/model` directive

| Command | Effect |
|---------|--------|
| `/model add <id> --provider=<type> [--protocol=<wire>] [--model=<id>\|--models=a,b] [--url=…] [--apiKey=sk-…\|$VAR] [--temperature=… --contextLength=… --maxTokens=… …] [--scope=project\|user]` | Create (or, with an existing id, update) a registration |
| `/model add <id> --protocol=<wire> --url=… --models=a,b [--apiKey=…]` | Same, without a provider type: a generic HTTP endpoint speaking the wire (§8) |
| `/model remove <id> [--scope=project\|user]` | Delete a registration and its stored parameters from one scope (§5) |
| `/model registered` | Table of registrations, keys **masked** (`sk-***abcd`) |
| `/model list [<filter>] [--provider=<type>] [--free]` | Merged listing of every selectable model (built-ins + registrations) |
| `/model use <id\|key\|index>` | Select a model |
| `/model current` | Show the selected model |
| `/model use-global <…>` | Select and persist as the session default |
| `/model update <id> [--temperature=… --apiKey=…] [--scope=project\|user]` | Change a registration's parameters in one scope |

`--provider=` filters by **type**, so `/model list --provider=gemini` shows the
base provider and every gemini registration together.

Autocomplete covers the whole surface: subcommand names, then per-subcommand
arguments — registration ids for `add`/`update`/`remove`, model references
(indexes, ids, `provider/model` keys) for `use`/`use-global` and the bare form,
and `--param=value` flags with their vocabulary (`--provider=`, `--protocol=`,
`--models=` of the provider chosen in the line, booleans).

Removed commands (see §10 for what replaced them):
`/model alias`, `/model unalias`, `/model install`, `/model uninstall`,
`/model ps`, `/model unload`, `/model endpoint`.

## 5. Storage and visibility

Registrations live in four files on two axes. The visibility axis is the one
`env.tson` uses — public structure, private secrets — and the scope axis says who
owns the entry: this project, or you across every project.

```text
.naru/config/registrations.tson         ← public, checked in: structure, params, env references
.naru/local/config/registrations.tson   ← private, gitignored: literal secrets
~/.naru/config/registrations.tson       ← your personal registrations, same split
~/.naru/local/config/registrations.tson ← …and their literal secrets
```

Reads merge the four, weakest first (user public, user private, project public,
project private), so:

```text
/model add personal --provider=gemini --scope=user      # every project can use it
/model add personal --apiKey=$WORK_KEY                  # this project overrides the key only
```

`personal` then resolves as *your* provider and URL with *this project's* key. A
scope writes only its own two files: saving a project override never rewrites your
personal entry, and rotating the personal one never touches the project's key.
`--scope` defaults to `project`, and `remove` takes it too — deleting the project
override uncovers the personal registration instead of destroying it.

The merge refuses to mix endpoints. If the project's `personal` names a different
`provider` (or a different `protocol`) than your personal one, the project's entry
replaces it entirely rather than overlaying field by field: a hybrid would aim your
gemini key at somebody else's API and fail as "the model rejected my key". An entry
that re-declares the *same* provider in a different case (`Gemini` / `gemini`) is
the same endpoint and overlays as usual.

`-Dnaru.userHome=<dir>` relocates the personal layer — for a test that must not
read your real `~/.naru`, or for a second set of machine-wide providers.

The rest of the rules are the project's two files and the personal two alike:

```tson
{
  personal: {
    provider: "gemini",
    apiKey: "$GEMINI_KEY_A",        // interpolated at request time
    temperature: 0.2
  },
  work:     { provider: "gemini", apiKey: "$GEMINI_KEY_B" },
  fast:     { provider: "gemini", model: "gemini-3.8-flash", apiKey: "$GEMINI_KEY_A" },
  litellm:  { protocol: "openai", url: "http://localhost:4000/v1", models: "qwen3-32b" },
  gpu:      { provider: "ollama", url: "http://gpu-box:11434" }
}
```

Rules:

- Any **string** value may contain `$NAME` / `${NAME}` placeholders — the same
  interpolation `NMsg.ofV(...)` uses. Placeholders are resolved when a request is
  built, so rotating an exported key needs no re-registration.
- A value containing `$NAME`/`${NAME}` references holds no secret, so it goes to
  the **public** file; a literal secret (e.g. `--apiKey=sk-…`) goes to the
  **private** file, and plain parameters are public. `/model registered` never
  prints a literal key, only its mask.
- Omitting `apiKey` entirely is valid: resolution falls through to the environment
  (§6), which is how a registration "finds its key by itself".

Both files are plain TSON — hand-editable, and the directive writes the same thing
you would. A generic endpoint is written with `protocol` and **no** `provider`
(the internal `custom` type is implied: `provider()` reports `custom`, but no
`provider` param is ever stored). Writing the internal `custom` type — or a wire
id that has no provider type — as a `provider` is rejected outright:
`provider: "custom"` and `provider: "anthropic"` can only mean a generic wire
from §8, and a hand-edited file must fail loudly. `openai` is a built-in
provider type now, so `provider: "openai"` is valid and registers OpenAI's own
API. The pre-rename spellings are rejected with hints: `provider: "openapi"`
(→ `openai` is now both a wire id and a provider type) and
`provider: "wire"` (→ the internal type is `custom`). `gemini` is deliberately
not among the rejected ids: as a provider it means the built-in gemini provider,
and its native wire shape is selected with `protocol: "gemini"` on top of it (§8).

## 6. Config resolution order

For any parameter of a registration (`apiKey`, `url`, timeouts, retries, ...):

1. **the registration's own value** — wins; `$VAR` references inside it are
   resolved against the layered env below, at request time;
2. **the layered env under `<instance id>.<param>`** — searched **session env
   first, then agent env, then the system environment**, so the most specific
   scope wins: `personal.apiKey` from a value set in the running session, else
   from `env.tson` / `/settings`, else from an exported variable;
3. **the type's default** — `GEMINI_API_KEY` for gemini, the provider's built-in
   base URL, default timeouts. Default env names go through the same layered
   env, so `GEMINI_API_KEY` may come from any of the three scopes — an exported
   variable is simply the last resort.

Step 3 is why `/model add mygem --provider=gemini` with no `--apiKey` still works
when `GEMINI_API_KEY` is exported: the registration inherits the provider's normal
key lookup.

The same three layers back every step, including `$VAR` interpolation, so a key
rotated in any scope takes effect on the next request — no re-registration, no
file edit. A blank value in a layer counts as unset: the lookup falls through to
the next layer instead of locking the name out.

## 7. Per-registration parameters

The `/model add` and `/model update` flags are generated from the core descriptor
vocabulary (`NaruRegistrationFields.fields()`), followed by the provider type's own
declarations (`NaruModelProvider.paramDeclarations()`). A canonical key is what is
stored; aliases fold onto it when a file is read.

### Core parameters

| Group | Canonical key | Kind | Read aliases | `/model` flag |
|-------|---------------|------|--------------|---------------|
| Identity | `provider` | text | — | `--provider=` |
| Identity | `protocol` | text | — | `--protocol=` |
| Endpoint | `url` | text | `baseUrl`, `baseURL`, `endpoint`, `host` | `--url=` |
| Endpoint | `apiKey` | text, secret | `apikey`, `api_key`, `key` | `--apiKey=` |
| Endpoint | `chatPath` | text | — | `--chatPath=` |
| Models | `model` | text | — | `--model=` |
| Models | `models` | text list | — | `--models=` |
| Sampling | `temperature` | float | — | `--temperature=` |
| Sampling | `contextLength` | integer | — | `--contextLength=` |
| Sampling | `maxTokens` | integer | — | `--maxTokens=` |
| Sampling | `nucleusThreshold` | float | — | `--nucleusThreshold=` |
| Sampling | `candidateCount` | integer | — | `--candidateCount=` |
| Sampling | `stop` | text list | — | `--stop=` (repeatable) |
| Behaviour | `thinkingTags` | raw element | — | `--thinkingTags=` |
| Behaviour | `thinkingCapability` | text | — | `--thinkingCapability=` |
| Behaviour | `thinkingDefault` | text | — | `--thinkingDefault=` |
| Behaviour | `tools` | boolean | — | `--tools=true\|false` |
| Behaviour | `probe` | boolean | — | `--probe=true\|false` |
| Behaviour | `enabled` | boolean | — | `--enabled=true\|false` |
| Behaviour | `free` | boolean | — | `--free=true\|false` |
| Behaviour | `local` | boolean | — | `--local=true\|false` |
| Timeouts | `timeout` | text (duration) | — | `--timeout=` |
| Timeouts | `readTimeout` | text (duration) | — | `--readTimeout=` |
| Timeouts | `connectTimeout` | text (duration) | — | `--connectTimeout=` |
| Timeouts | `retryPeriod` | text (duration) | — | `--retryPeriod=` |
| Timeouts | `maxRetries` | integer | — | `--maxRetries=` |

`apiKey` aliases fold to the canonical `apiKey` field, and a literal credential is
stored in the private file and masked in listings; a `$NAME` reference stays public
and is interpolated at request time.

### Provider-declared parameters

Provider extensions declare their own knobs with a label, description, kind, aliases,
suggested values and secret flag. They appear in `/model` completion for the selected
provider type and in the settings form beside the core fields. The shipped
declarations are:

| Provider type | Canonical key | Kind | Read aliases | Purpose |
|---------------|---------------|------|--------------|---------|
| `llamacpp` | `bin` | text | `binary` | `llama-server` executable path |
| `llamacpp` | `tmp` | text | `tmpDir` | scratch directory for downloads/staging |
| `llamacpp` | `chatPath` | text | — | chat-path override (declared for documentation) |
| `llamacpp` | `probe` | boolean | — | reachability probe (declared for documentation) |
| `llamacpp` | `tools` | boolean | — | native tool calls (declared for documentation) |
| `custom` | `embedding` | boolean | — | expose a generic endpoint as an embedding provider |
| `custom` | `cachingMode` | text | `cacheMode` | `NONE`, `AUTOMATIC_PREFIX`, `EXPLICIT_INLINE`, `EXPLICIT_RESOURCE` |
| `openrouter` | `httpReferer` | text | `referer` | optional `HTTP-Referer` attribution header |
| `openrouter` | `xTitle` | text | `title` | optional `X-Title` attribution header |
| `gemini` | `cacheTtl` | text (duration) | — | TTL for native Gemini `CachedContent` resources |

Provider-owned keys that are not declared by anyone remain round-trippable as
undeclared extras, but they have no secret/suggestion/validation treatment. A
provider that wants a custom credential kept private must declare it with the
secret flag.

Timeouts and retries also resolve from the layered environment under the instance id:

| Key | Default |
|-----|---------|
| `<id>.connectTimeout` | `120s` |
| `<id>.readTimeout` | `120s` |
| `<id>.timeout` | alias for both |
| `<id>.maxRetries` | `5` (fallback `model.maxRetries`) |
| `<id>.retryPeriod` | `2s` exponential backoff (fallback `model.retryPeriod`) |

Values are merged into every model selected under that instance id, so
`/model use personal/gemini-3.8-flash` selects *personal's* configuration —
including its key — not the base provider's.

**`--tools` on a cloud provider.** Catalog capabilities are an upper bound: a
provider advertises that its endpoint accepts a `tools` parameter, not that a
model reliably honours it. `<id>.tools=false` (or `/model add … --tools=false`)
now over-rides that claim on every provider — OpenRouter included — and routes the
model through tool-call emulation instead of native calls. A model that writes its
calls as text is recognised by default in both streamed and batched responses,
including the common `<function=name><parameter=…></function>` and
`<tool_call>{…}</tool_call>` spellings.

**Per-model overrides (`.naru/models/*.md`).** Front matter merges into the model's
request env on every call:

```markdown
---
emulate_tool_calls: true        # force emulation even when the catalog claims tools
tool_call_start: "<tool_call>"  # the tags the model actually emits
tool_call_end: "</tool_call>"
tool_result_start: "<tool_result>"
tool_result_end: "</tool_result>"
---
```

A tag pair must give both ends; a half-configured pair falls back to the emulator's
defaults (`<|tool_call|>` / `<|end_tool_call|>`). These keys are honoured in the
batched and the streamed path alike.

**Where these files come from.** NARU resolves the model file — `default.md`,
`<model>.md`, or `<model>@<tag>.md` for a `name:tag` model id — through four
sources, in order; every source that has the file contributes, and later sources
merge over earlier ones:

| Order | Source | Location |
|-------|--------|----------|
| 1 | classpath | `META-INF/naru/models/<file>.md` in any jar on the classpath |
| 2 | user home | `~/.naru/models/<file>.md` |
| 3 | workspace | the shared nar store `models` dir for `net.thevpc.naru:naru` |
| 4 | project/folder | `.naru/models/<file>.md` walking working dir up to project dir |

The `naru-llm-models` extension ships defaults for models known to write their
tool calls as text (e.g. `qwen2.5-coder`, `apodex/apodex-1.1-mini:free`); a
`.naru/models/<file>.md` of your own simply overrides them.

## 8. Wire types: `openai`, `anthropic`, `gemini`

A registration has two independent knobs:

| Knob | Meaning |
|------|---------|
| `--provider=<type>` | **Who** serves the model: enumerates its models, resolves capabilities, provides the default key. A built-in provider type (`gemini`, `openai`, `ollama`, `openrouter`, ...) or the generic `custom` type for an endpoint with no provider class (§8). |
| `--protocol=<wire>` | **How** the request is shaped: `openai`, `anthropic`, or `gemini` (native `generateContent`). Optional — defaults to the provider's own wire shape. |

The two knobs are orthogonal: `--provider` picks *who*, `--protocol` picks *how*,
and a registration only needs the one it variations on.

Pointing NARU at an HTTP endpoint with no built-in provider class is a generic
`custom` registration — `--protocol` alone, no `--provider=`:

```text
/model add litellm  --protocol=openai    --url=http://localhost:4000/v1 --models=qwen3-32b --apiKey=$LITELLM_KEY       ← generic endpoint, no provider class
/model add claude2  --protocol=anthropic --url=https://api.anthropic.com --models=claude-sonnet-4 --apiKey=$ANTHROPIC_KEY
/model add cpt      --provider=openai    [--url=http://myproxy:4000/v1]  --apiKey=$OPENAI_API_KEY                   ← OpenAI's own API, --url= re-points it
/model use litellm/qwen3-32b
```

- `openai` — OpenAI-compatible `POST {url}/chat/completions`, sending
  `Authorization: Bearer <key>` only when a key resolves
- `anthropic` — Anthropic Messages `POST {url}/v1/messages` with `x-api-key` +
  `anthropic-version` headers and the Messages body shape (`system` hoisted to top
  level, required `max_tokens`, `tool_use`/`tool_result` content blocks)
- `gemini` — Google's native `POST {url}/models/{model}:generateContent`

A generic `custom` registration exposes only the models you declare with
`--models=`/`--model=` (there is no provider class to list them for you), and no
`--models` means nothing to list. Wire types are ordinary registration parameters
(§7): `url`, `models`, `chatPath`, `contextLength`, `tools`, `probe`, and the
timeout/retry keys. An endpoint with no `--apiKey` is fine too (`Authorization` is
simply omitted).

`--protocol` also **overrides a built-in provider's** wire shape — the one case
that matters today is speaking native Gemini against Google's API (required for
`CachedContent` resource caching, which the OpenAI-compatible route cannot do):

```text
/model add native --provider=gemini --protocol=gemini --apiKey=$GEMINI_KEY_A
```

Wire ids are what the providers themselves declare, not a central registry: every
provider has a `defaultProtocol()` — the wire it speaks when none is configured —
and a `supportedProtocols()` set — its own default plus any override shapes it has
code for (§11). The generic `custom` type declares `openai`, `anthropic` and
`gemini`; a dialect provider (`mistral`, `openrouter`) declares its own id plus
`openai`; `ollama` declares none, so its single `api/chat` shape cannot be
re-pointed. Unknown `--protocol` values are **rejected** by `/model add`; a wire
id the provider does not declare is *ignored with a warning* at runtime (its
default wire is used) — never silently substituted, never fatal.

There is no second mechanism for this any more: `/model endpoint` and the
`custom.endpoints.*` environment keys are **gone**, and `custom/<endpoint>/<model>`
addresses nothing.

## 9. Availability, probing, and listings

- A registration contributes models only when it can be used: its API key resolves
  (§6) and, when it targets a custom URL, passes the reachability probe. The probe
  is a short-timeout `GET` on the base URL (3 s connect/read, 5 s TTL cache); any
  HTTP response counts as reachable, and `probe=false` opts out entirely. No key →
  no models → the instance simply doesn't appear.
- `/model list` is the merged, single list: base providers and registrations
  together, annotated with their type when the instance id differs from it.
  Indexes printed there are what `/model use <n>` resolves against, exactly as
  before.
- Two registrations of the same provider may legitimately report **different model
  sets** — each enumerates with its own key.
- Live model enumeration is cached per (`type()`, wire protocol, url, api key),
  so five gemini registrations sharing a key and endpoint cost one lookup, not
  five.

### 9.1 Restricting what the project may use

The catalog is what *can* be called. Four config keys say what **may** be called,
and they apply to every session of the project — including ones started by a
script, a routine, or a teammate who never heard of them:

| Key | Value | Effect |
|-----|-------|--------|
| `model.filter.allowProviders` | comma-separated instance ids | only these providers survive |
| `model.filter.denyProviders` | comma-separated instance ids | these are refused, even inside the allow-list |
| `model.filter.denyModels` | comma-separated `provider/model` keys | hide one model, keep its provider |
| `model.filter.localOnly` | `true` | only endpoints that are local (see §7, the `local` parameter) |

```bash
# a project that must not leave the machine
/settings set --public model.filter.localOnly=true
# ...and a personal escape hatch, in the private file that shadows it
/settings set --private model.filter.localOnly=false
```

What the enforcement is worth: a denied model disappears from `/model list`, from
the positional indexes, and from best-fit auto-selection, and a call to it is
refused before any transport is built. The filter is a **policy**, not a display
setting — the desktop's "hide this model" checkbox is the other, independent axis
(see §12).

Four rules worth knowing, each because the loose reading was worse:

- **Ids are instance ids.** `allowProviders=team` speaks the vocabulary the
  listing prints; `allowProviders=gemini` does not unlock a `team` registration
  that happens to be on gemini.
- **An empty allow-list allows everything.** It does not deny everything: writing
  the key with no value is "no restriction", which is what people mean by it.
- **`denyModels` needs a whole key.** A bare `s-model` is refused with a warning
  instead of being guessed at as `ollama/s-model` — the guess would hide a model
  on a server nobody named.
- **A bad value is ignored and reported**, not fatal. `localOnly=maybe` restricts
  nothing and says so in the transcript; a workspace that refuses to start over a
  typo is a worse trade.

Each key resolves through the normal env chain (see *Session settings*, §1): agent
env, then the project's private file, then its public file, then `-Dkey=value` as
the weakest layer. Two consequences worth planning around: a host embedding naru
can override a checked-in policy for its own process with
`workspace.agentEnv().put(...)`, and `-Dmodel.filter.localOnly=true` cannot loosen
a project that already set the key — the policy file beats the launch flag, same as
every other key. There is deliberately no "tools-only models" key: tool support is
only known by building the protocol and probing it, which would cost one round trip
per model per listing. Declare `tools=true` on a registration you own (§7) and hide
the third-party ones you do not want with `model.filter.denyModels`.

## 10. What was removed, and what replaces it

Everything below is a **clean cut**: no import, no compat reads — old config files
keep working for nothing, you re-create what you need with `/model add`.

**Aliases are dropped.** `/model alias`, `/model unalias` and the alias form of
`/model update` are gone, and `aliases.tson` (both `.naru/model/aliases.tson` and
the legacy `.naru/models/aliases.tson`) is no longer read: delete it. A
registration id *is* the name now, and it can carry configuration — which an alias
never could (an alias was only selectable if its target already existed in the
catalog, and could not hold an API key):

```text
// was: seek = ollama/deepseek-coder-v2:16b, contextLength=163840
/model add seek --provider=ollama --model=deepseek-coder-v2:16b --contextLength=163840
/model use seek            ← bare id works (§3)
```

**Custom endpoints are dropped.** `/model endpoint add|remove|list`, the
`custom.endpoints.*` environment keys and the `custom/<endpoint>/<model>` address
are gone; wire-type registrations (§8) are the one concept:

```text
// was: /model endpoint add litellm --url=http://localhost:4000/v1 --models=qwen3-32b
/model add litellm --protocol=openai --url=http://localhost:4000/v1 --models=qwen3-32b --apiKey=$LITELLM_KEY
```

**Ollama lifecycle commands move to `/ollama`,** where they belong:

| Was | Now |
|-----|-----|
| `/model install <m>` | `/ollama pull <m>` |
| `/model uninstall <m>` | `/ollama rm <m>` |
| `/model ps` | `/ollama ps` |
| `/model unload <m>` | `/ollama unload <m>` |

## 11. Provider API: `type()`, `newInstance()`, and the wire shape

Adding a provider is unchanged — implement `NaruModelProvider` and it is discovered
by SPI. Three additions make registrations and `--protocol` work:

```java
public interface NaruModelProvider {
    String name();                                   // the instance id (unchanged)
    default String type() { return name(); }         // implementation type: "gemini", "ollama", ...
    default NaruModelProvider newInstance(String id) // same implementation, new instance id
    default String defaultProtocol() { return "openai"; }   // the wire spoken when --protocol is unset
    default Set<String> supportedProtocols() { return Set.of(defaultProtocol()); } // override shapes (§8)
    default List<NaruModelParamDeclaration> paramDeclarations() { return List.of(); } // provider-owned knobs (§7)
}
```

`paramDeclarations()` is the additive extension point for provider-owned knobs. Each
declaration names a canonical key, label, description, value kind (`TEXT`, `INT`,
`FLOAT`, `BOOL`, `TEXT_LIST`, `RAW`), optional aliases/suggested values and whether a
literal value is secret. Core fields keep priority when a provider also declares a
core knob for documentation; everything else becomes a first-class form row and `/model`
flag for that provider type without a core release.

The two protocol members are the whole wire decision: `defaultProtocol()` is the
provider's own wire id (a dialect provider returns `mistral`, `openrouter` or
`ollama`), `supportedProtocols()` the override shapes it has code for — naming the
default explicitly is a no-op. A provider whose shape is genuinely fixed (`ollama`)
overrides with an empty set, so `/model add --protocol=` rejects the flag instead
of silently accepting a wire that would not be spoken. On the OpenAI-compatible
base, ids map straight onto concrete wire classes (`NaruModelProtocolOpenAICompat`,
`NaruModelProtocolAnthropicCompat`, `NaruModelProtocolGeminiNative`) — there is no
registry of wire types to extend, writing a new wire means writing its class and
building it in `createDefaultProtocol`/`createProtocol`.

Because every configuration lookup in the wire layer is already keyed by the
provider's *name* (`<name>.apiKey`, `<name>.url`, `<name>.timeout`), an instance
created by `newInstance("personal")` is automatically scoped to `personal` — no
protocol or serializer changes are needed to support N instances with N keys.

Type-scoped behaviour (`--provider=` filtering, ollama `pull`/`rm`/`ps`/`unload`,
probe caching) reads `type()` instead of `name()`.

## 12. In the desktop: Settings → Models & providers

The same store, without a command line. The section opens with one row per
registration — `Id · Provider · Wire · Where · On` — where **Where** says which of
§5's files owns each field: `project`, `user`, or `project over user` when this
checkout overrides your personal entry. Selecting a row prints its parameters with
the keys masked (`sk-***1234`), each tagged with the file it came from.

The editor below the table is generated from the same descriptor vocabulary: every core
field has its own row with kind-appropriate validation, labels, suggestions and an
owner badge, and the selected provider's declared parameters appear as first-class
form rows in a **Provider parameters** section. Undeclared extras remain in their own
small table, so provider-specific values still round-trip without inventing form
controls for them. The **Project / User** radio picks which file a save writes to;
a provider's declared secret literal is masked here and stored privately, exactly as
in the CLI. The buttons are icon-with-tooltip controls; nothing here is a second set
of rules — a write goes through `NaruModelRegistrationRules`, the same checks
`/model add` and `/model update` apply, so an unknown provider type, an invalid
declared kind or a stripped identity refuses with the same sentence in the status
line. `provider` and `protocol` offer their vocabularies as candidates, because
guessing a provider type is the one typo that registers nothing.

Deleting says what actually survives: a scope that does not declare the id refuses
(it would delete nothing), and a scope that does warns when the other layer still
declares it and will reappear underneath.

**The hidden list at the bottom is a different axis.** It changes what the model
picker shows in *this* window, on *this* machine, for *this* project, and writes no
project file at all — a provider you never use is not a provider your teammates may
not run. Type a provider name to hide the whole instance, or a full
`provider/model` key to hide one model; `＋` hides and `－` shows the selected entry
again. The chooser's typed text, sort and facet checkboxes are remembered the same
way and restored when you reopen it, and an entry listed only as hidden keeps its
original spelling so hiding twice is one row to remove, not two. Nothing is hidden
by a policy: §9.1's keys still decide what may run, and a listing that dropped
models says how many more this project's picker settings are hiding.

## 13. Recap

1. `/model add <id> --provider=<type> [--apiKey=$VAR] [--model=…] [--params…]`
   registers a named instance of a provider — repeat it to register the same
   provider with different keys.
2. Models are addressed `<id>/<model>`; `/model list` shows everything selectable,
   `/model registered` shows what you registered (keys masked).
3. Config resolves: registration value (`$VAR` interpolated) → `<id>.*` env key →
   provider default (`GEMINI_*` env var), so a registration can pick its key up
   from the environment on its own.
4. Wire types (`openai`, `anthropic`, `gemini`, selected with `--protocol=`) are
   the *only* way to point at a custom HTTP endpoint — `/model endpoint` and
   `custom.endpoints.*` are gone, as are aliases (recreate both as registrations);
   ollama lifecycle commands live in `/ollama`.
