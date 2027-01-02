# JavaClaw

JavaClaw is a Java-based personal AI assistant that runs on your own devices. It acts as a control plane (gateway) for an AI agent that can interact across multiple communication channels, manage tasks, execute shell commands, browse the web, and more — all while keeping your data local.

> NOTE: this project was originally created as a demo to show the use of JobRunr, JavaClaw is now an open invitation to the Java community, let’s build the future of Java-based AI agents together ☕.

## Features

- **Multi-Channel Support** — Chat UI (WebSocket), Telegram, Discord, WhatsApp, Microsoft Teams, and an extensible plugin-based channel architecture
- **Task Management** — Create, schedule (one-off, delayed, or recurring via cron), and track tasks as human-readable Markdown files
- **Extensible Skills** — Load skills from `workspace/skills/` and from `skills jar` packages on the classpath
- **LLM Provider Choice** — Plug in OpenAI, Anthropic, your Claude Pro/Max subscription (via the official Claude Code CLI), or Ollama (local); switchable during onboarding
- **MCP Support** — Model Context Protocol client for connecting external tool servers
- **Shell & File Access** — Agent can read/write files and run bash commands on your machine
- **Smart Web Tools** — Brave web search and intelligent web scraping
- **Background Jobs** — Powered by JobRunr with a built-in dashboard at `:8081`
- **Privacy-First** — Runs entirely on your own hardware; no data leaves unless you configure an external LLM

## Technology Stack

| Layer | Technology |
|---|---|
| Language | Java 25 |
| Framework | Spring Boot 4.0.3, Spring Modulith 2.0.3 |
| LLM | Spring AI 2.0.0-SNAPSHOT (OpenAI, Anthropic, Ollama) |
| Agent | Spring AI Agent Utils |
| MCP | Spring AI MCP Client |
| Jobs | JobRunr 8.5.0 |
| Database | H2 (embedded, file-backed) |
| Templating | Pebble 4.1.1 |
| Frontend | htmx 2.0.8 + Bulma 1.0.4 |
| Discord | JDA 6.1.1 |
| Telegram | Telegrambots 9.4.0 |

## Project Structure

```
JavaClaw/
├── base/           # Core: agent, tasks, tools, channels, config
├── app/            # Spring Boot entry point, onboarding UI, web routes, chat channel
└── plugins/
    ├── brave/      # Brave web search integration
    ├── discord/    # Discord Gateway channel plugin
    ├── playwright/ # Browser automation tools
    ├── teams/      # Microsoft Teams webhook channel plugin
    └── telegram/   # Telegram long-poll channel plugin
```

## Getting Started

### Prerequisites

- Java 25
- Gradle (or use the included `./gradlew` wrapper)
- An LLM API key (OpenAI / Anthropic), a Claude Pro/Max subscription with [Claude Code](https://code.claude.com) installed and logged in (`claude auth login`), **or** a running [Ollama](https://ollama.com) instance

### Run

```bash
./gradlew :app:bootRun
```

After a configuration change (onboarding, settings) JavaClaw has to start again to use it. `bootRun`, the launcher scripts and the Docker image set `JAVACLAW_SUPERVISED=true`: JavaClaw then exits with code 75 and is started again with the new configuration. Started any other way (from the IDE, plain `java -jar`) it keeps running and logs that the new settings apply after it is started again. To run the jar, start it through the launcher script, which starts it again on exit code 75 and stops on any other:
```bash
./gradlew :app:bootJar
./javaclaw.sh java -jar app/build/libs/app-1.0.0-SNAPSHOT.jar    # Linux, macOS
javaclaw.cmd java -jar app\build\libs\app-1.0.0-SNAPSHOT.jar     # Windows
```

You can also build a docker image and use it as follows (from the cloned repo); `--restart on-failure` starts the container again after a configuration change:
```bash
./gradlew app:jibDockerBuild
docker run -d --name javaclaw --restart on-failure -p 127.0.0.1:8080:8080 -p 127.0.0.1:8081:8081 -v javaclaw:/javaclaw jobrunr.io/javaclaw
docker logs -f javaclaw
```

The container's home directory (see [Home Directory](#home-directory)) is `/javaclaw`, here kept in the volume `javaclaw`.

Then open [http://localhost:8080/onboarding](http://localhost:8080/onboarding) to complete the guided onboarding.

The web chat listens on 127.0.0.1 only; set `SERVER_ADDRESS` (e.g. `SERVER_ADDRESS=0.0.0.0`) to listen on another address, but note there is no login yet.
The JobRunr dashboard (8081) listens on all network interfaces (JobRunr cannot bind it to one address yet), so on a shared network set `jobrunr.dashboard.username` and `jobrunr.dashboard.password`.

### Onboarding

1. **Welcome** — Introduction screen
2. **Provider** — Choose Ollama, OpenAI, Anthropic, or Claude subscription
3. **Credentials** — Enter your API key and model name
4. **Agent Prompt** — Customize the agent's instructions (`AGENT.md`) with your personal info (name, email, role, etc.)
5. **MCP Servers** — Optionally configure Model Context Protocol servers
6. **Channel/Tool Plugins** — Optional steps such as Telegram, Discord, and other plugin-provided setup
7. **Complete** — Review and save your configuration

Configuration is saved in `application.yaml` in the home directory and applies after JavaClaw has started again.

## Home Directory

JavaClaw keeps everything it stores in one directory: `~/.javaclaw`, or the one the environment variable `JAVACLAW_HOME` names.

`JAVACLAW_HOME` must be an absolute path, or `.` for the current directory.

| Path | Purpose |
|---|---|
| `application.yaml` | Your settings, written by the onboarding and the settings pages |
| `workspace/` | The agent's workspace, see below |
| `data/app.mv.db` | The database: chats, tool permissions and background jobs |

On the first start, when `workspace/` does not exist yet, JavaClaw creates it with the default `AGENT.md`, `INFO.md` and skills. After that it leaves the folder alone.

### Moving Data From a Repository Folder

Earlier versions kept the data in the folder they ran in. To move it once, stop JavaClaw and run this in that folder:

```bash
mkdir -p ~/.javaclaw/data
mv app/src/main/resources/application.private.yaml ~/.javaclaw/application.yaml
mv workspace/app.mv.db ~/.javaclaw/data/
cp -R workspace ~/.javaclaw/
```

Scheduled and recurring tasks still point at their files in the old folder, so schedule them again.

To keep working in the repository folder instead, start JavaClaw there with `JAVACLAW_HOME=.`, after moving the settings and the database once (the workspace stays where it is):

```bash
mkdir -p data
mv app/src/main/resources/application.private.yaml application.yaml
mv workspace/app.mv.db data/
```

## Workspace

The `workspace/` directory in the home directory is the agent's:

| Path | Purpose |
|---|---|
| `workspace/AGENT.md` | System prompt — edit during onboarding or at any time |
| `workspace/INFO.md` | Environment context injected into every prompt |
| `workspace/context/` | Agent memory and long-term context files |
| `workspace/skills/` | Drop a `SKILL.md` here to add new capabilities |
| `workspace/tasks/` | Task files, date-bucketed (`yyyy-MM-dd/HHmmss-<state>-<name>.md`) |
| `workspace/tasks/recurring/` | Cron-scheduled recurring task templates |

### Task States

`todo` → `in_progress` → `completed` / `awaiting_human_input`

## Channels

### Chat (built-in)

Available at [http://localhost:8080/chat](http://localhost:8080/chat). Uses WebSocket for real-time delivery and falls back to REST polling when no WebSocket session is active.

### Chats, titles and `/new`

Every conversation (the web chat, a Telegram chat, a Discord channel, …) can have several chats; the one you used last is the active one, and new messages go there.

- **New chat**: type `/new` in any channel, optionally followed by a name (`/new Trip to Lisbon`; on Telegram also `/new@yourbot`). It starts a fresh chat and keeps the old one. The command itself never reaches the model.
- **Titles**: after the first exchange, the model gives the chat a short title in the background. If that fails, the first line of your first message becomes the title. Titles in a conversation are unique: a duplicate becomes `Title #2`.
- **Web chat**: the sidebar lists your web chats (latest first) with a search field, and the other channels' conversations below them, read-only. Click a chat to switch to it, or use the pencil in the header to rename it.

### Telegram

Configure during onboarding or by setting:

```yaml
agent:
  channels:
    telegram:
      token: <your-bot-token>
      username: <your-telegram-username>
```

### Discord

Configure during onboarding or by setting:

```yaml
agent:
  channels:
    discord:
      token: <your-discord-bot-token>
      allowed-user: <your-discord-user-id>
```

### WhatsApp

WhatsApp connectivity uses [wacli](https://github.com/openclaw/wacli), a small Go CLI that pairs as a
WhatsApp Web linked device. There is no Java WhatsApp library — JavaClaw launches `wacli` as a
subprocess and receives inbound messages through a local webhook.

**1. Install wacli**

```bash
# macOS
brew install openclaw/tap/wacli

# Linux
go install github.com/openclaw/wacli@latest
```

**2. Pair your phone**

Run the following and scan the QR code with WhatsApp on your phone (Settings → Linked devices → Link a
device):

```bash
wacli auth
```

**3. Configure**

Configure during onboarding or by setting:

```yaml
agent:
  channels:
    whatsapp:
      enabled: true
      allowed-chat-jid: "1234567890@s.whatsapp.net"
```

`allowed-chat-jid` is the JID of the single WhatsApp chat the assistant responds in. During
onboarding you pick it by name from your synced chats, so you rarely need to type it — WhatsApp also
issues opaque `@lid` identifiers that cannot be derived from a phone number. To find one yourself:

```bash
wacli chats list                    # every chat, with its JID
wacli chats list --query "alice"    # search by name
```

Only one-to-one chats are accepted. Groups, newsletters and broadcasts are deliberately refused:
the assistant authorises by chat, so every member of a group would be able to instruct it — and the
agent can run shell commands. Point it at your own "Message Yourself" chat to talk to the assistant
from your own number. `wacli` itself is taken from your `PATH`.

> **Disclaimer:** wacli uses the unofficial WhatsApp Web protocol — use at your own risk.

### Microsoft Teams

Teams delivers messages to a bot through [Azure Bot Service](https://learn.microsoft.com/azure/bot-service/):
Microsoft calls a public HTTPS webhook on JavaClaw, and JavaClaw answers through the Bot Framework
Connector API.

**1. Expose the webhook**

The webhook lives at `/api/teams/webhook`. Azure must be able to reach it over public HTTPS, so for
a self-hosted setup put a tunnel in front of JavaClaw, for example:

```bash
ngrok http 8080   # gives you https://<random>.ngrok-free.app
```

**2. Create the bot**

In the Azure portal, create an **Azure Bot** resource, set its messaging endpoint to
`https://<your-host>/api/teams/webhook`, and enable the **Microsoft Teams** channel. Note the bot's
App ID, create a client secret for it, and note your Tenant ID.

**3. Configure**

Configure during onboarding or by setting:

```yaml
agent:
  channels:
    teams:
      enabled: true
      app-id: <bot-app-id>
      app-secret: <bot-client-secret>
      tenant-id: <azure-tenant-id>
      allowed-user-id: <your-entra-object-id>
```

`allowed-user-id` is the only Teams user the assistant responds to: either your Microsoft Entra
object ID (Azure portal → Microsoft Entra ID → Users) or your Teams user ID (`29:...`). It is
required, because the agent can run shell commands; without it every message is ignored. Every
webhook call must carry a valid Bot Framework JWT (signature, issuer, audience, expiry and
`serviceUrl` are checked), so requests that do not come from Microsoft are rejected with `401`.

The assistant only responds in personal (1:1) chats with the bot. Messages in team channels or group
chats are ignored, even from the allowed user, because replies can contain shell output or file
contents. Messages the agent sends on its own, e.g. from scheduled tasks, also only go to the 1:1 chat.


## Skills

Skills extend the agent's capabilities at runtime without code changes. Create a directory under `workspace/skills/<skill-name>/` containing a `SKILL.md` file and the agent will load it automatically via `SkillsTool`.

### Skills As Jars (SkillsJars)

You can also package skills into a jar (or use a prebuilt one) and put it on the runtime classpath. JavaClaw can load skills from `classpath:/META-INF/skills`.

1. Add a dependency that contains the skills (example):

```gradle
dependencies {
  runtimeOnly("com.skillsjars:some-skill-pack:VERSION")
}
```

2. Configure the classpath scan path:

```yaml
agent:
  skills:
    paths: classpath:/META-INF/skills
```

3. Ensure the jar contains this layout:

```text
META-INF/skills/<skill-name>/SKILL.md
```

`SKILL.md` must include YAML frontmatter with a `name` (this is what you invoke):

```md
---
name: <skill-name>
description: <optional>
---
<instructions...>
```

See the SkillsJars docs for packaging and published skill packs: https://www.skillsjars.com/

## Dashboard

JobRunr's job dashboard is available at [http://localhost:8081](http://localhost:8081) for monitoring background task execution.

## Configuration

Key properties, which you can set in `application.yaml` in the [home directory](#home-directory):

| Property | Description |
|---|---|
| `agent.workspace` | Path to the workspace root (default: `workspace/` in the home directory) |
| `agent.onboarding.completed` | Set to `true` after onboarding is done |
| `agent.skills.paths` | Classpath resource roots to scan for skills (e.g. `classpath:/META-INF/skills`) |
| `spring.ai.model.chat` | Active LLM provider/model |
| `javaclaw.tools.dynamic-discovery.enabled` | Enable dynamic tool discovery (Tool Search Tool pattern) instead of exposing all tools up front |
| `jobrunr.dashboard.port` | JobRunr dashboard port (default: `8081`) |
| `jobrunr.background-job-server.worker-count` | Concurrent job workers (default: `1`) |

In the native executable, `jobrunr.dashboard.enabled` and `jobrunr.background-job-server.enabled` are fixed when it is built; changing them later has no effect.

### Dynamic Tool Discovery

When enabled, JavaClaw uses Spring AI's "Tool Search Tool" pattern ("tool search") so the model discovers relevant tools at runtime instead of receiving every tool definition up front.

Use it when:
- You have many tools (plugins, MCP servers, skills) and prompts are getting large.
- The model picks the wrong tool because the tool list is too big or too similar.

```yaml
javaclaw:
  tools:
    dynamic-discovery:
      enabled: true
      # Optional tuning:
      max-results: 8
      lucene-min-score-threshold: 0.25
```

Flag behavior:
- `enabled=true` (default): uses the Tool Search advisor (dynamic discovery, Lucene keyword search).
- `enabled=false`: eager tool exposure (legacy behavior).

Notes:
- Tool search quality depends on `@Tool(description = "...")`. Keep descriptions specific and disambiguating.
- Tuning: raise `lucene-min-score-threshold` to be stricter; lower it if tools are not found. Adjust `max-results` to control how many tools get surfaced.

### Browser Automation in the Native Executable

The jar brings Playwright's driver with it; the native executable does not. To use browser automation with it, put the driver in a folder once, install Chromium with it, and point `PLAYWRIGHT_DRIVER_DIR` at the folder. Use the Playwright version in `gradle/libs.versions.toml` (here 1.65.1), and the folder for your platform: `mac-arm64`, `mac`, `linux`, `linux-arm64` or `win32_x64`.

```bash
v=1.65.1; platform=mac-arm64
mkdir -p ~/.javaclaw/playwright-driver && cd ~/.javaclaw/playwright-driver
curl -fLO https://repo1.maven.org/maven2/com/microsoft/playwright/driver/$v/driver-$v.jar
curl -fLO https://repo1.maven.org/maven2/com/microsoft/playwright/driver-bundle/$v/driver-bundle-$v.jar
unzip -q driver-$v.jar 'driver/package/*' && unzip -q driver-bundle-$v.jar "driver/$platform/*"
mv driver/package driver/$platform/* . && rm -r driver *.jar
./node package/cli.js install chromium
export PLAYWRIGHT_DRIVER_DIR=~/.javaclaw/playwright-driver
```

On Windows the folder holds `node.exe` instead of `node`; set the variable with `setx PLAYWRIGHT_DRIVER_DIR "%USERPROFILE%\.javaclaw\playwright-driver"`.

## Running Tests

```bash
./gradlew test
```

Tests cover task management, Telegram and Discord channel authorization/flow, onboarding steps, and the full Spring context.

## More info?

[Release Demo Video](https://www.youtube.com/watch?v=_n9PcR9SceQ)
[Website](https://clawrunr.io/)
[Release Blog post](https://www.jobrunr.io/en/blog/clawrunr/)

## License

This project is open-source. See [LICENSE](license.md) for details.
