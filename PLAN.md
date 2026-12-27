# Builder: plan

A Paper plugin that makes PvP arenas: type `/build a small desert duel arena`, an AI model designs it, the server places it, and you save it as a `.schem`.

Researched 2026-12-27. Provider rules change often, so recheck them when you reach each provider phase.

## Goal

Themed 1v1 duel arenas for custom practice plugins. Fair and playable comes first, pretty second: an open middle, detail around the edges, mirrored cover.

Styles, in order:

1. **Flat themed arenas:** square platform, border, objects on top (desert, ice, library).
2. **Buildings and city scenes.**
3. **Floating islands**, like [OriginBuilds' 15 Duel Arenas](https://builtbybit.com/resources/15-duel-pvp-arenas-vol1.42409/).

## Model access

All three work as plain HTTPS calls from the plugin. No command-line tools needed, and no credits to buy.

| Provider | Route | Cost | Catches |
|---|---|---|---|
| Google | Free-tier Gemini API key from AI Studio | Free | The AI Pro plan does not pay for these calls. Free-tier prompts are used to improve Google's products. The top models (Carbon, Neon, 3.1 Pro) are paid only. Start with `gemini-3.8-flash`, compare with `gemini-4-hydrogen`. |
| Anthropic | API key, paid by the [monthly API credit for Max](https://support.claude.com/en/articles/17154008-monthly-api-credits-for-max-ultra-and-team-plans) | Included in Max | Claimable around 2027-01-02. Separate from Claude usage limits. Don't set the key as `ANTHROPIC_API_KEY` on the PC, or Claude Code will use it instead of the plan. |
| OpenAI | [Sign in with ChatGPT, local app flow](https://developers.openai.com/siwc/token-sharing-open-source), which spends the plan's usage | Included in Plus | Preview feature. OpenCode appeared to use the plan on 2026-12-27. The offer lasts 4 months. Requires streaming requests. |

Never reuse Claude or Google subscription login tokens inside the plugin: both forbid it. Keys and logins are never committed.

## Target

- **Paper 26.3**, **Java 25**, Maven, running on a local PC.
- **WorldEdit** for placing, undo and `.schem` files. FastAsyncWorldEdit should drop in if arenas get large.
- **[Commando](https://github.com/stevanoac/Commando)** v1.0.4 for commands, bundled into the plugin.
- **Private** GitHub repo. Because WorldEdit is GPL-3.0, use GPL-3.0 if it goes public.

## How a build works

1. You run `/build <description>`, optionally with a reference folder.
2. **Plan:** the model picks the theme, size, block palette and layout.
3. **Design:** it answers with building instructions (boxes, cylinders, domes, lines, patterns, scatter, placed objects). It designs one half; the plugin mirrors or rotates it.
4. **Check:** the plugin verifies block names, size limit, no dangerous blocks, mirrored spawns, a floor without holes and a closed boundary.
5. **Look and fix:** the plugin draws views of the design, sends them back, and the model corrects it. At most 3 rounds.
6. WorldEdit places it.

Models are good at layout and regular shapes, weak at irregular detail. So plugin code generates trees, rocks and terrain, and detailed objects (ships, props) come from `.schem` files.

## References

Put files in `plugins/Builder/references/<name>/` and run `/build --ref <name> ...`. The plugin reads the folder and attaches what it finds:

- **Images** (screenshots): sent to the model for style.
- **`.schem` files** you own: the plugin sends their views, size and block palette. Small ones can also be placed directly into a build.

References are for style, not for copying. Don't commit other people's images or builds.

## Settings

- `config.yml`: provider, model, size limit, fix rounds.
- `/builder provider <name>` and `/builder model <name>`: switch in game.
- Keys and tokens live in a separate file in the server folder.

## Phases

Each phase ends in something that works, is pushed to GitHub, and gets a release tag.

| Phase | What gets built | Done when |
|---|---|---|
| 0. Setup | Private repo, Java 25, Paper 26.3 test server, Gemini key | An empty plugin loads and the code is on GitHub |
| 1. First build | `/build` with Gemini and WorldEdit, undo, safety checks | You describe something simple, it appears, and you can undo it |
| 2. Flat themed arenas | Shapes, patterns, borders, mirroring, basic trees and rocks, placing `.schem` objects, fairness checks | You can fight in a fair desert, ice or library arena |
| 3. Better quality | Look and fix, reference folders | Fixed builds clearly beat first attempts |
| 4. All providers | Claude and ChatGPT, provider and model switching | The same prompt works on all three |
| 5. Release (v1.0) | Save `.schem` with spawn points, follow-up edits, README | A practice plugin can load a generated arena |
| 6. Harder styles | Buildings and city scenes, then floating islands | Each style gives an arena worth using |

Phase 3 is the real test of quality. If arenas are still weak there, change the approach before adding more. If Gemini's free limits get in the way, move ChatGPT earlier.

## Open question

What the practice plugin needs from an arena (spawn points, corners, file format). Decide by Phase 5.

## Later, only if wanted

In-game settings menu, preview before placing, a mod for real screenshots, 1.8.9-compatible export.
