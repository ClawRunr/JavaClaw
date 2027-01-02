# JavaClaw - Java Edition of OpenClaw

This project represents a Java version of OpenClaw. OpenClaw is an open-source, personal AI assistant designed to run on your own devices. It acts as a control plane (Gateway) for an assistant that can interact across multiple communication channels.

### Key Capabilities of OpenClaw
- **Multi-Channel Integration:** Supports platforms like WhatsApp, Telegram, Slack, Discord, Google Chat, Signal, iMessage, Microsoft Teams, Matrix, and more.
- **Background Daemon:** Runs as a background service to handle tasks and messages autonomously.
- **Extensible Skills:** Modular capabilities that can be added to enhance the assistant's functionality.
- **Local Control:** Designed for privacy and control, running on your own hardware.

---

## Technology Stack
- **Java 25**, Spring Boot 4.0.3, Spring Modulith 2.0.3
- **Job Scheduling:** JobRunr 8.6.1 — background jobs, dashboard on `:8081`
- **LLM Integration:** Spring AI 2.0.0-SNAPSHOT (OpenAI, Anthropic, Ollama)
- **MCP:** Spring AI MCP Client (Model Context Protocol)
- **Agent Framework:** Spring AI Agent Utils (Anthropic agent framework)
- **Database:** H2 (embedded)
- **Templating:** Pebble 4.1.1
- **Discord:** JDA 6.1.1 (Gateway / WebSocket)
- **Telegram:** Telegrambots 9.4.0 (long-polling)

---

## Module Structure

```
root
├── base/               ← Core: agent, tasks, tools, channels, config
├── app/                ← Spring Boot entry point, onboarding UI, web routes, chat channel
├── providers/
│   ├── anthropic/      ← Anthropic (Claude) API-key provider
│   ├── claude-code/    ← Claude Pro/Max subscription via the official Claude Code CLI
│   ├── openai/         ← OpenAI (GPT) provider
│   ├── ollama/         ← Ollama local provider (no API key required)
│   └── google/         ← Google Gen AI (Gemini) provider
└── plugins/
    ├── telegram/       ← Telegram long-poll channel
    ├── brave/          ← Brave web search tool
    ├── discord/        ← Discord Gateway channel
    └── playwright/     ← Playwright browser tool
```

`app` depends on `base` + all `providers/` + all `plugins/`. `ChatChannel` lives inside `app/`.

Each **provider** implements `AgentOnboardingProvider` (in `base`) and self-registers via Spring Boot auto-configuration (`META-INF/spring/…AutoConfiguration.imports`) — same drop-in mechanism as plugins, independent of the app's component scan. Each **plugin** is an optional Spring Boot auto-configuration module that contributes tools or channels.

---

## Java Implementation Strategy (JavaClaw)

### Task Management
- Tasks are stored as Markdown files in the `workspace/tasks` folder.
- Path format for normal tasks: `yyyy-MM-dd/<HHmmss>-<name>.md`.
- Path format for recurring tasks: `recurring/<name>.md`.
- **States:** `todo`, `in_progress`, `completed`, `awaiting_human_input` — stored in YAML frontmatter (not in the filename).
- Task file format: YAML frontmatter with `task`, `createdAt`, `status`, `description` fields.
- The task `id` is the absolute file path, set by `FileSystemTaskRepository` on first save.

### Core Task Flow
```
User/Agent → TaskManager.create()
  → Task written as .md file via TaskRepository
  → JobRunr enqueues a TaskHandler.ExecuteTask(taskId) job, which TaskHandler.run() handles
  → TaskHandler: marks in_progress → prompts Agent → marks completed/awaiting_human_input
  → On error: resets status back to todo (retried up to 3 times by JobRunr)
```

### Core Components
- **`TaskManager`** (`base/src/main/java/ai/javaclaw/tasks/TaskManager.java`): Creates, schedules (immediate, specific-time, or cron), and manages recurring tasks. Saves via `TaskRepository`, then enqueues to JobRunr by task ID.
- **`Task`** (`base/.../tasks/Task.java`): Immutable value class. Fields: `id` (absolute file path), `name`, `createdAt`, `status`, `description`. Mutation via `withStatus()` / `withFeedback()`.
- **`TaskRepository`** (`base/.../tasks/TaskRepository.java`): Interface for task persistence — `save(Task)`, `getTaskById(String)`, `getTasks(LocalDate, Status)`, `save(RecurringTask)`, `getRecurringTaskById(String)`.
- **`FileSystemTaskRepository`** (`base/.../tasks/FileSystemTaskRepository.java`): Implements `TaskRepository`; handles all file I/O, YAML frontmatter serialization/deserialization, directory management, and filename sanitization.
- **`TaskHandler`** (`base/.../tasks/TaskHandler.java`): `@Job(retries=3)`-annotated; executes task via agent prompt; returns `TaskResult(Status newStatus, String feedback)` record (nested inside `TaskHandler`). Resets to `todo` on exception.
- **`RecurringTask`** (`base/.../tasks/RecurringTask.java`): Immutable value class for recurring task templates stored in `workspace/tasks/recurring/`.
- **`RecurringTaskHandler`** (`base/.../tasks/RecurringTaskHandler.java`): JobRunr worker spawning normal tasks from recurring templates on cron schedule.
- **`TaskNotFoundException`** (`base/.../tasks/TaskNotFoundException.java`): Thrown when a task file cannot be found or read by its ID.

### Home Directory
`JAVACLAW_HOME` (property `javaclaw.home` in `application.yaml`, default `~/.javaclaw`) holds everything JavaClaw stores, and is read at runtime:
- `application.yaml`: the user's settings, written by `ConfigurationManager`.
- `workspace/`: `agent.workspace`, see below.
- `data/app.mv.db`: The one H2 database (`spring.datasource.url`), used by JobRunr, the chat sessions and the tool grants. JobRunr migrates its own tables; the rest is ours: Flyway runs the migrations in `base/src/main/resources/db/migration/` at startup, before JobRunr, and every change is a new `V<n>__*.sql` (never edit an existing one).
  When upgrading Spring AI, compare its `org/springframework/ai/session/jdbc/schema-h2.sql` with ours and add a migration if it changed.

The tests and the ahead-of-time processing run with their own `JAVACLAW_HOME` (`app/build.gradle`), so a developer's settings cannot get into them.

### Workspace
The repository's `workspace/` holds the defaults: `base/build.gradle` packages its `AGENT.md`, `INFO.md` and `skills/`, and `DefaultWorkspaceFiles` copies them on the first start, when the workspace does not exist yet. Paths below are in the home directory.
- `workspace/AGENT.private.md`: System instructions + user-specific information (edited during onboarding step 4; falls back to `AGENT.md`).
- `workspace/AGENT.md`: Fallback system-instructions file when `AGENT.private.md` is absent.
- `workspace/AGENT-ORIGINAL.md`: Template / backup of original AGENT.md.
- `workspace/INFO.md`: Environment context auto-injected into every prompt; `{ENVIRONMENT_INFO}` names the workspace as the working directory (`AgentEnvironment`).
- `workspace/context/`: Agent memory and context storage (e.g. `jobrunr.md`).
- `workspace/skills/`: Extensible skill files (`SKILL.md` per skill, loaded dynamically by `SkillsTool`).
- `workspace/tasks/`: Date-bucketed task files + `recurring/` sub-folder.
- `workspace/agents/`: Subagent definition files (`<name>.md`) — see "Agents (Subagents)" below.

---

## Agent System

**`DefaultAgent`** (`base/src/main/java/ai/javaclaw/agent/DefaultAgent.java`) wraps Spring AI's `ChatClient`.

**Prompt construction** (`MainChatClientProvider.java`):
- System prompt = `workspace/AGENT.private.md` (falls back to `workspace/AGENT.md`) + `workspace/INFO.md`
- **Advisors**: `SimpleLoggerAdvisor`, `ToolSearchToolCallingAdvisor` (falls back to plain `ToolCallingAdvisor`), Session Extensions turn advisors (`TurnAdvisors`, wrapping Spring AI's session advisors; chat history in the database, see `agent/session/SessionStoreConfiguration`)
- **Tool approval** (#100): `agent.approval.allow` in `application.yaml` lists the tools that run without asking (read-only ones by default) and `agent.approval.deny` the tools that never run (their calls get "This tool is blocked by JavaClaw's settings."); a name in both is denied, and every other tool call of the main agent needs the owner's confirmation. In the web chat the owner can also choose **Always allow** / **Always deny**: a grant (`ToolGrants`, table `tool_grant` in the database) that decides every later call of the tool everywhere, channels and scheduled tasks included, until revoked on the **Tool permissions** page (Vaadin `ToolPermissionsView` in `ui`, at `/ui/settings/tool-permissions`). Order: deny list, deny grant, allow grant, allow list, ask. Lasting decisions are only offered where the request says so (`AgentRequest.canGrant()`, set by the web chat). `PolicyToolCallingManager` is the `ToolCallingManager` bean with that policy, shared by the tool loop (plain or tool search's) and the turn advisors; subagents keep their own managers. The turn parks in the session log (`TurnService`) and survives a restart. `ToolApprovals` reads what a session waits on, records decisions and logs every outcome (`allowed`, `denied`, `allowed_always`, `denied_always`, `allowed_by_grant`, `denied_by_grant`, `moved_on`, `denied_by_policy`, `no_one_to_ask`) as one INFO line; `Agent.decide()` resumes the turn with `TurnStatusAdvisor.decisions(...)`. Only a request with `AgentRequest.canAsk()` is left parked: the HTMX web chat, and a messaging channel's private chat with the owner (Telegram private chat, Discord DM, WhatsApp chat, Teams personal chat — each channel decides). There `ChannelApprovals` sends one request per waiting call with `/approve_<id>` and `/deny_<id>` (the id is the first 6 hex digits of the call key's SHA-256, so it survives a restart), handles those commands before the model like `/new`, and resumes the turn in the same chat. For everyone else (group chats, server channels, scheduled tasks, Vaadin) the turn never parks: `DefaultAgent` puts `canAsk` into the tool context, and `PolicyToolCallingManager` does not run a call that would ask, giving the model "No one could be asked to approve this action here, so it was not run.". `SessionTurns` interrupts a turn left running by a crash or restart before a new one starts.

**Default Tools** always injected:
| Tool | Purpose |
|---|---|
| `JavaClawTaskTool` | `createTask`, `scheduleTask`, `scheduleRecurringTask` |
| `CheckListTool` | Multi-step structured tracking (one `in_progress` at a time) |
| `FileSystemTools` | Read/write/edit files; relative paths are in the workspace, absolute paths can be anywhere |
| `SmartWebFetchTool` | Intelligent web scraping |
| `SkillsTool` | Loads `SKILL.md` files from `workspace/skills/` |
| `McpTool` | Runtime MCP server management |
| MCP tools | `SyncMcpToolCallbackProvider` callbacks |
| subagent `TaskTool` | Dispatch to subagents in `workspace/agents/` |
| auto-discovered tools | e.g. `BraveWebSearchTool` (only if Brave API key configured) |

**Supported LLM Providers** — each lives in its own `providers/<name>/` module and contributes its `AgentOnboardingProvider` through an `@AutoConfiguration` class registered in the module's `AutoConfiguration.imports`. Each provider in `agent.llm.providers.*` is built through a `ChatModelFactory` SPI implementation and registered in `DefaultChatClientRegistry`; the `default` entry is the main agent's provider:

| Provider | Module | Default Model | API Key |
|---|---|---|---|
| `anthropic` | `providers/anthropic` | `claude-sonnet-4-6` | Required |
| `claude-code` | `providers/claude-code` | `claude-sonnet-5-5` (picked from a dropdown) | Not required (Claude Code CLI login) |
| `openai` | `providers/openai` | `gpt-5.4` | Required |
| `ollama` | `providers/ollama` | `qwen3.5:27b` | Not required (local) |
| `google.genai` | `providers/google` | `gemini-3-flash-preview` | Required |

**Claude subscription (`claude-code`)** is a port of the Hermes "Claude Subscription DirectSDK" provider. JavaClaw never reads or sends the Claude Code credential: `ClaudeCodeChatModel` starts a fresh `claude -p` process per model call (stream-json in/out, native tools/skills/settings/memory/compaction off, `--max-turns 1`), replays the conversation as stream-json frames and returns the one assistant turn, so JavaClaw's own `ToolCallingAdvisor` keeps the agent loop. A request-scoped loopback `AdmissionRelay` (Claude Code's `ANTHROPIC_BASE_URL`) forwards only the first Messages request upstream, applies prompt-cache hygiene (`RelayPayloads`) and also serves an inert MCP endpoint that advertises JavaClaw's tools to the CLI while refusing to run them. Claude Code's own assistant messages (signed thinking included) ride along in assistant-message metadata so unchanged turns replay byte for byte. Requirements: `claude` installed (`JAVACLAW_CLAUDE_COMMAND` overrides the lookup) and logged in (`claude auth login`, or `JAVACLAW_CLAUDE_CONFIG_DIR` for a separate config dir). `ANTHROPIC_API_KEY`/`ANTHROPIC_BASE_URL`/Bedrock/Vertex overrides in JavaClaw's environment are refused rather than silently billing an API key, and a custom base URL is rejected. `AgentOnboardingProvider.readinessProblem()` lets onboarding check `claude auth status` before saving.

---

## Channel Architecture

```
Incoming message → ChannelMessageReceivedEvent (channel name, message text)
  → ChannelRegistry routes to Agent
  → Agent.respondTo() → Channel.sendMessage()
```

- **`ChannelRegistry`**: Registers channels, tracks last-active channel so background task replies are routed correctly.
- **`DiscordChannel`**: JDA `ListenerAdapter`; accepts DMs from the configured user and guild messages only when the bot is mentioned.
- **`TelegramChannel`**: `SpringLongPollingBot`; filters by `allowedUsername`; stores `chatId` for routing background replies.
- **`ChatChannel`**: WebSocket-first delivery (`setWsSession()`/`clearWsSession()`); falls back to buffering replies in `ConcurrentLinkedQueue` exposed via `drainPendingMessages()` REST endpoint when no WebSocket session is active. Web chat responses stream live: `Agent.respondTo(conversationId, question, ResponseListener)` uses `ChatClient.stream()` and reports each token via the listener callback (`onToken`/`onComplete`/`onError`); `ChatChannel` supplies a listener that pushes JSON frames (`chunk`, `done`, `error` — see `StreamFrameType`) to the browser over the WebSocket. `Channel` itself knows nothing about streaming; all other channels use the blocking `respondTo`/`sendMessage()` path. When a turn waits for approval it sends an `approval` frame; each waiting call's tool row shows its full arguments with **Allow**/**Deny**, which send a `toolDecision` frame (session id + tool call key). The outcome goes out as a `decided` frame to every tab showing the session, and the rest of the answer streams like any other. A parked session shown again (reload, switching) marks its waiting calls in the history's `data-tools`.

---

## Configuration Management

- **`ConfigurationManager`** (`base/src/main/java/ai/javaclaw/configuration/ConfigurationManager.java`): Updates nested YAML key-value paths in the runtime config file via SnakeYAML. Publishes `ConfigurationChangedEvent` on update; `JavaClawApplication` then exits with code 75 (debounced by `RestartDebouncer`), and the launcher (`javaclaw.sh` / `javaclaw.cmd`), `bootRun` or Docker's `--restart on-failure` starts a new process that reads the new configuration.
- Runtime config file: `<home>/application.yaml` (imported into `application.yaml` via `spring.config.import`; read at startup and mutated by onboarding and the agents UI). `application.yaml` holds static defaults only.
- Key config paths:
  - `agent.onboarding.completed` — set to `true` after onboarding
  - `agent.workspace` — path to workspace root (`<home>/workspace/`)
  - `agent.llm.providers.<name>.*` — `provider`, `base-url`, `api-key`, `model` per named provider (the `default` entry drives the main agent)
  - `jobrunr.background-job-server.worker-count: 1`
  - `jobrunr.dashboard.port: 8081`

---

## Agents (Subagents)

The main assistant can delegate to subagents. Each subagent is defined by two pieces:

- **Instructions**: a Markdown file `workspace/agents/<name>.md` with `name`, `description`, and `model` frontmatter plus a Markdown body (the subagent's instructions).
- **Provider config**: a named `agent.llm.providers.<name>` entry in `<home>/application.yaml` (`provider`, `base-url`, `api-key`, `model`). The subagent's `model:` frontmatter is the routing value — its own provider-entry name.

**`SubagentStore`** (`base/.../llm/SubagentStore.java`) reads/writes the Markdown files. `MainChatClientProvider` wires a subagent-dispatch `TaskTool` backed by a per-provider `ChatClient.Builder` map keyed by provider name.

The management UI (`GET /settings/agents`, template `settings/agents.html.peb`) is driven entirely by htmx fragments instead of a JSON API:

- **`AgentPageController`** (`app/src/main/java/ai/javaclaw/agents/AgentPageController.java`, an `@Controller`) serves HTML fragments:
  - `GET /settings/agents/fragments/list` → `settings/agents/list.html.peb`
  - `GET /settings/agents/new` and `GET /settings/agents/{name}/edit` → `settings/agents/drawer.html.peb`
  - `POST /settings/agents`, `PUT /settings/agents/{name}`, `DELETE /settings/agents/{name}` (form-encoded; validation errors return `422` + `HX-Retarget: #agent-drawer`)
- The page shell loads the list via `hx-trigger="load"`, opens the drawer via `hx-get` + `hx-on:htmx:after-swap`, saves via `hx-post`/`hx-put`, and deletes via `hx-delete` + `hx-confirm`. The only remaining JavaScript is drawer open/close, provider→default-model cascade, and enabling 422-response swaps.

---

## Tools and Capabilities
- **File System:** Read, write, and edit files.
- **Shell:** Execute bash commands.
- **Web:** Search (Brave API) and smart web fetching.
- **MCP:** Support for Model Context Protocol tools (via `SyncMcpToolCallbackProvider`).
- **Skills:** Custom modular skills loaded from `workspace/skills/` at runtime.
- **Channels:** Chat, Telegram, and Discord are implemented.

---

## Frontend Notes
- **Templating (https://pebbletemplates.io/):** Server-rendered HTML uses Pebble templates (suffix `.html.peb`) under `app/src/main/resources/templates/`. Base template: `templates/base.html.peb`.
- **Bulma (https://bulma.io/documentation):** Bulma v1.0.4 (CDN) is used for all web layout — CSS-only, mobile-first, semantic classes + modifiers like `is-primary`, `is-loading`, `is-danger`. Bulma v1 relies heavily on CSS variables. Themes are collections of CSS variables, so branding and light/dark adjustments can be done without rewriting component markup. Use Bulma layout primitives (`section`, `container`, `columns`, `card`, `message`, `progress`, `hero`) and helper classes instead of bespoke layout CSS where possible.
- **htmx v2.0.8 (https://htmx.org/docs/):** htmx is a strong fit for this app because it keeps the interaction model server-driven: the server returns HTML fragments, not JSON, and htmx swaps them into the DOM. We are using `hx-boost` which "boosts" normal anchors and form tags to use AJAX instead (preventing reloading of css and js). This has the nice fallback that, if the user does not have javascript enabled, the site will continue to work. Both Bulma and htmx are already included in `base.html.peb`.

### Onboarding UI
Entry point: `GET /index` → `IndexController.java` (redirects to `/onboarding/`) → `OnboardingController.java`. Session-based flow:
1. Welcome
2. Provider selection — dynamically populated from all `AgentOnboardingProvider` beans (Anthropic, OpenAI, Ollama, Google Gen AI, + any future providers)
3. Credentials (API key + model — skipped for providers where `requiresApiKey()` is `false`)
4. `AGENT.md` editor (system prompt customization)
5. MCP servers configuration (optional)
6. Plugin-contributed steps (e.g. Telegram bot token, Brave API key, Playwright) — injected by each plugin's `OnboardingProvider`
7. Complete summary

Templates live under `templates/onboarding/`, with plugin steps contributed from their own modules. Saves config via `ConfigurationManager.updateProperty()`.

---

## Key Architectural Patterns

| Pattern | Usage |
|---|---|
| **Event-Driven** | `ChannelMessageReceivedEvent`, `ConfigurationChangedEvent`, JobRunr background dispatch |
| **Template Method** | `AbstractTask` subclassed by `Task`, `RecurringTask` |
| **Strategy** | Multiple `Channel` implementations (Discord, Telegram, Chat) |
| **Record Types** | `TaskResult`, `CheckListItem` — structured LLM response types |
| **Markdown as State** | Tasks stored as `.md` files — queryable, diffable, human-readable |
| **Single Agent Instance** | `DefaultAgent` wraps `ChatClient`; all prompts routed through it |
| **Server-Driven HTML** | htmx + Pebble; progressive enhancement, works without JS |

---

## Native Executable

Built with GraalVM 25 (`GRAALVM_HOME` names it): `./gradlew :app:nativeCompile` writes `app/build/native/nativeCompile/javaclaw`. The builder takes most of the machine's memory unless its heap is capped with `-PnativeImageMaxHeap=12g` (or `ORG_GRADLE_PROJECT_nativeImageMaxHeap=12g`); it needs more than 10 GB, and a cap makes the build slower. What the libraries don't ship for the native image is in `app/src/main/java/ai/javaclaw/NativeRuntimeHints.java`, for Netty's macOS DNS library in `base/src/main/java/ai/javaclaw/NettyMacOsDnsHints.java`, and for JobRunr's migrations in `base/src/main/java/ai/javaclaw/tasks/JobRunrStorageConfiguration.java`.

Smoke test, from the repository root with Java 25: `java smoke-test/SmokeTest.java <executable or app jar>`. It starts JavaClaw under the launcher in a fresh temporary directory, with a fresh `JAVACLAW_HOME` and a fake model server (no API key), checks the home directory, the web chat, tool approval, a Vaadin page, a scheduled task, web fetch, the restart after a configuration change and tool search, and exits with 1 on any failed check. `--playwright` also checks browser automation (the native executable needs `PLAYWRIGHT_DRIVER_DIR`, see the README). Run it on the jar too, to tell a native problem from a general one.

---

## Tests

- `base/src/test/` — `TaskManagerTest`, `TaskHandlerTest`, `FileSystemTaskRepositoryTest`: task lifecycle + file persistence; `DefaultChatClientRegistryTest` and `SubagentStoreTest`: model registry + subagent storage; `ConfigurationManagerTest`: YAML path updates; `ToolApprovalTest`, `ToolApprovalSettingsTest`, `ToolGrantsTest`, `ChannelApprovalsTest`, `SubagentToolApprovalTest` and `SessionStoreConfigurationTest` (restart while parked): tool approval on the real advisors, wired as in the test fixture `ApprovingAgents`.
- `plugins/discord/src/test/` — `DiscordChannelTest`, `DiscordOnboardingProviderTest`: authorized Discord flow + onboarding config handling.
- `plugins/telegram/src/test/` — `TelegramChannelTest`: unauthorized user rejection, authorized message flow (mocked).
- `providers/claude-code/src/test/` — `ClaudeCodeChatModelIntegrationTest`: the real `claude` CLI against a fake loopback upstream (no credentials or inference; skipped without `claude`); `RelayPayloadsTest`: cache-hygiene transforms ported from the Hermes admission tests; `ClaudeCodeRequestTest`, `SseCaptureTest`, `ClaudeCodeCliTest`, `ClaudeCodeModelsTest`.
- `app/src/test/` — `OnboardingControllerTest`: session-based workflow; `AgentPageControllerTest`: agents page fragment + validation behavior; `JavaClawApplicationTests`: full Spring context load in an empty home; `JavaClawHomeTest`: the paths under a given home and the default workspace files; `ToolApprovalBrowserTest`: Allow/Deny, Always allow/deny, reload and tabs in headless Chromium; `ToolPermissionsViewBrowserTest`: the Vaadin Tool permissions page in headless Chromium.
