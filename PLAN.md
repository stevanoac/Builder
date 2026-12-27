# Builder: plan

A Paper plugin that builds whatever you describe: type `/build a small stone watchtower`, an AI model designs it, and the server places it.

It is a general building tool. Houses, statues, terrain, ships and PvP arenas are all just things you can ask for, so no feature is made for only one of them.

Researched 2026-12-27. Provider rules change often, so recheck them when you reach each provider.

## Model access

All three work as plain HTTPS calls from the plugin. No command-line tools needed, and no credits to buy.

| Provider | Route | Cost | Catches |
|---|---|---|---|
| Google | Free-tier Gemini API key from AI Studio | Free | Often overloaded (seen 2026-12-27). Free-tier prompts are used to improve Google's products. The top models (Carbon, Neon, 3.1 Pro) are paid only. |
| OpenAI | [Sign in with ChatGPT, local app flow](https://developers.openai.com/siwc/token-sharing-open-source), which spends the plan's usage | Included in Plus | Preview feature. OpenCode appeared to use the plan on 2026-12-27. The offer lasts 4 months. Requires streaming requests. |
| Anthropic | API key, paid by the [monthly API credit for Max](https://support.claude.com/en/articles/17154008-monthly-api-credits-for-max-ultra-and-team-plans) | Included in Max | Claimable around 2027-01-02. Separate from Claude usage limits. Don't set the key as `ANTHROPIC_API_KEY` on the PC, or Claude Code will use it instead of the plan. |

Never reuse Claude or Google subscription login tokens inside the plugin: both forbid it. Keys and logins are never committed.

## Target

- **Paper 26.3**, **Java 25**, Maven, running on a local PC.
- **WorldEdit** for placing, undo and `.schem` files. FastAsyncWorldEdit should drop in if builds get large.
- **[Commando](https://github.com/stevanoac/Commando)** v1.0.4 for commands, bundled into the plugin.
- **Private** GitHub repo. Because WorldEdit is GPL-3.0, use GPL-3.0 if it goes public.

## How a build works

1. You run `/build <description>`, later with an optional reference folder.
2. The model answers with building instructions. Each part is a shape (box, sphere, dome, cylinder, cone, pyramid, ramp or line) with a mix of blocks, and can be mirrored.
3. The plugin checks them: real block names, size limit, no dangerous blocks.
4. From Phase 4, the plugin draws views of the design and the model corrects it, at most 3 rounds.
5. WorldEdit places it, and `/build undo` removes it.

Models are good at layout and regular shapes, weak at irregular detail. So plugin code generates trees, rocks and terrain, and detailed objects can come from `.schem` files.

## Phases

Each phase ends in something that works and is pushed to GitHub.

| Phase | What gets built | Done when |
|---|---|---|
| 0. Setup | Repo, test server, empty plugin | Done |
| 1. First build | `/build`, undo, safety checks, debug mode, model switching, chat style | Done |
| 2. Dependable models | Automatic retries when a provider is busy, a button to try another model, ChatGPT sign-in | Done |
| 3a. Shapes (built, waiting for in-game test) | Round shapes, lines, slopes, block mixes, mirroring | Builds are no longer just boxes |
| 3b. Nature and objects | Generated trees, rocks and terrain, placing your own `.schem` objects, rotated copies | Trees and terrain look natural, and your own objects appear in builds |
| 4. Better quality | Look and fix, reference folders for images and `.schem` files | Fixed builds clearly beat first attempts |
| 5. Working with builds | Follow-up edits ("make the roof taller"), saving as `.schem`, undo that survives restarts | A build can be changed and reused |
| 6. Release (v1.0) | Claude, README, setup steps | Someone else could install it |

Phase 4 is the real test of quality. If builds are still weak there, change the approach before adding more. Claude can move earlier once the API credit is claimed, since it only needs a key.

## References (Phase 4)

Put files in `plugins/Builder/references/<name>/` and run `/build --ref <name> ...`:

- **Images:** sent to the model for style.
- **`.schem` files** you own: the plugin sends their views, size and block palette.

References are for style, not for copying. Don't commit other people's images or builds.

## Later, only if wanted

In-game settings menu, preview before placing, a mod for real screenshots, 1.8.9-compatible export.
