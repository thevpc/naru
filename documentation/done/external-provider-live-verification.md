# External provider live verification — done

Completed on 2026-12-26. Closes **Track C** of
`documentation/plans/remaining-feature-closure.md`.

## Audit result

Every row in `documentation/thinking-control-mapping.md` §Verified matrix carries either:

- a dated **verified** line with the live/source evidence (OpenRouter, Gemini native rows,
  NVIDIA Qwen, llama.cpp `/props`, Ollama native Qwen), or
- a dated **unverified** line naming the concrete credential/service/model blocker observed on
  2026-12-25 (missing `OPENAI_API_KEY`, `ANTHROPIC_API_KEY`, `CEREBRAS_API_KEY`,
  `MOONSHOT_API_KEY`, `DASHSCOPE_API_KEY`; DeepSeek `402 insufficient_balance_error`; Groq
  `401 invalid_api_key`; Mistral `429 rate_limit exceeded`; xAI `403 permission-denied`; NVIDIA
  missing models/timeouts; Ollama model not installed; partial Gemini 4 quota/503), or
- the explicit legacy **retired 2026-07-30** status for GitHub Models and the `n/a` provider
  preset row for Colibri/generic custom endpoints.

No credential values or request bodies are stored in the repository. The environment on
2026-12-26 still has no new credential set for the missing-key providers and the same
service-side blockers for the credited providers; per the closure plan, no unverified row is
upgraded and no verification date is fabricated. The documented 2026-12-25 live evidence and
explicit blocker notes are the accepted final state for those rows.

## Verification

- Audited all 36 matrix rows in `documentation/thinking-control-mapping.md`.
- Added an audit note under the matrix recording the 2026-12-26 review and that no new live
  claim was made without a new live run.
- Full reactor install remains green (no adapter code changed by this audit).
