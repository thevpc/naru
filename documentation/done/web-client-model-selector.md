# Web client model selector — done

Completed on 2027-01-01.

- The built-in web client loads `GET /models` on Connect and presents a Model dropdown:
  - default option shows the server default model;
  - model entries show `provider/model`, with `[local]` / `[free]` markers;
  - selections are sent as the `model` field on turn and pending-input requests.
- Missing model-catalog requests fall back to a single Default model option without breaking chat.
- `NaruAdaptersTest` checks the page includes the model selector and `/models`; compiled page
  JavaScript verified with Node (`node --check`).
