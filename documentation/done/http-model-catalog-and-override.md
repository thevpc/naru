# HTTP model catalog and per-turn model override — done

Completed on 2027-01-01.

- `GET /models` returns:
  - `default`: the server's configured model key (or null);
  - `models`: `{key, provider, model, local, free, contextLength, tools, vision, thinking, embedding}` entries from the session registry;
  - `issues`: provider/model discovery diagnostics.
- Turn and pending-input requests accept an optional `"model":"provider/model"` field.
  - `NaruServerSupport.submit(..., NaruModelConfig override)` opens the handle, applies the model to all non-completed tasks (including resumed sessions), then submits the input.
  - The selected model is saved with the task and remains in effect for subsequent turns until overridden again.
- `NaruAdaptersTest` verifies `/models` discovers multiple providers and a turn-level model override switches answers and persists.
