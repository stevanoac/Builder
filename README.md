# Builder

A Paper plugin that builds what you describe. Type `/build a small stone watchtower`, an AI designs it, and WorldEdit places it.

> [!IMPORTANT]
> **Builder is a personal project for testing and fun, not a plugin for public servers.** Use it on your own server or with people you trust, and keep a backup of any world you care about. It has no limits per player and no protection against misuse, and it comes without any warranty.

> [!WARNING]
> **Anthropic, OpenAI and OpenCode keys haven't been tested with real accounts.** They were written from each service's documentation and only tried against a fake copy of it. If one doesn't work, turn on `/builder debug`, try again, and report the error it shows. Gemini keys and signing in with ChatGPT are tested.

## What you need

- Paper 26.3 with Java 25
- WorldEdit 7.4.6 or newer
- An account with one of the services below

## Install

1. Run `mvn package` and copy `target/Builder-1.1.jar` into the server's `plugins` folder, next to WorldEdit.
2. Start the server once, so it creates `plugins/Builder`.
3. Connect a service.
4. Type `/build` and what you want.

## Connect a service

Paste a key between the quotes in `plugins/Builder/keys.yml`. If your file is from an older version, add the missing line yourself. A new key works for the next build. Run `/builder models` to load the models it gives you, then click one.

| Service | Line in `keys.yml` | Cost | Tested |
|---|---|---|---|
| [Gemini](https://aistudio.google.com/apikey) | `google: ""` | Has a free tier, which is often overloaded | Yes |
| ChatGPT plan | None. Use `/builder login` | Uses your plan's limits | Yes |
| [Anthropic](https://platform.claude.com/settings/keys) | `anthropic: ""` | Paid for each build | **No** |
| [OpenAI](https://platform.openai.com/api-keys) | `openai: ""` | Paid for each build | **No** |
| [OpenCode](https://opencode.ai/console) | `opencode: ""` | Paid for each build | **No** |

- Open the ChatGPT sign-in link on the PC that runs the server.
- OpenCode's free models only work inside OpenCode itself, so Builder needs credit on your account. It offers OpenCode's GPT and Claude models, not the others.
- Everything except Gemini is for admins only, because the owner pays for it.
- Never share `keys.yml` or `chatgpt.json`.

## Commands

`/build help` and `/builder help` explain every command in game. The main ones:

| Command | What it does |
|---|---|
| `/build <description>` | Designs a build |
| `/build improve <what to change>` | Changes your last build |
| `/build undo`, `/build redo` | Removes your last build, or brings it back |
| `/build history` | Goes to an earlier build, or builds it again |
| `/builder settings` | Model, limits, outline and connections |

| Permission | Allows | Default |
|---|---|---|
| `builder.build` | `/build` | Operators |
| `builder.admin` | `/builder`, the paid services and raising the size limit | Operators |

## Before you let friends use it

- **Blocks are free.** Players can break a build and keep the blocks, so think twice before giving `builder.build` to players in survival.
- **Your limits are shared.** Every build uses your key, and there is no limit per player.
- **Protected land is ignored.** Builder doesn't check WorldGuard regions or claims.
- **A build replaces what is in its way.** Keep it clear of chests and other builds. The outline shows where it will go.
- **Descriptions leave your server.** They go to the service you picked, with pictures of the build when you improve it. Google may use free-tier requests to improve its products.

## Licence

[GPL-3.0](LICENSE)
