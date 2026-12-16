<div align="center">

<img src="ui/icon.svg" alt="Mindbook" width="120">

# Mindbook

### Your AI agents, your terminals and your notes in one calm place, on your computer and your phone.

![Free](https://img.shields.io/badge/price-free-06B6D4?style=for-the-badge)
![No account](https://img.shields.io/badge/account-none-6366F1?style=for-the-badge)
![Linux and Android](https://img.shields.io/badge/Linux%20%2B%20Android-ready-D946EF?style=for-the-badge)
![MIT License](https://img.shields.io/badge/license-MIT-FB7185?style=for-the-badge)

[**🚀 Install on a computer**](#-install-on-a-computer) · [**📱 Get the phone app**](https://github.com/Tariq-Anjum/Mindbook/releases/latest/download/Mindbook.apk) · [**🤖 Let an AI do it**](#-let-an-ai-agent-do-it)

<img src="docs/images/desktop-home.png" alt="Mindbook in the browser: spaces and agents on the left, an overview of every agent, a box to ask an agent, the inbox and open to-dos" width="860">

</div>

## 📓 What is this?

You run several AI coding agents (Claude Code, Codex, Pi, OpenCode and others) in **[Herdr](https://herdr.dev)**, a terminal workspace for agents. Mindbook is the place where you keep an eye on all of them and keep your notes, in the browser and on your phone:

- **See every agent at a glance:** who is working, who **needs you**, who has finished.
- **Step into any terminal**, read it in colour and type into it, even from the phone.
- **Hand a question to an agent in the background** and get back only the answer.
- **A notebook and organizer** around it: notes, to-dos, an inbox and a memory your agents can add to.

## 👋 Who is it for?

For anyone who works with AI agents in the terminal and wants a light, private control room that belongs to them: no cloud account, no subscription, no tracking.

## ✨ What can it do?

| | |
| --- | --- |
| 🧭 **Agents board** | Every agent in every Herdr space, with its state and how full its memory (context) is. The ones waiting for you come first. |
| 🖥️ **Live terminals** | Open any agent's terminal in a tab, in colour, split like in Herdr. Type a message, or press keys such as Esc, Tab, arrows and Ctrl-C. |
| ⚡ **Quick replies** | One tap for yes, no, continue or 1, 2, 3. When an agent asks you to run a command yourself (like `! bash deploy.sh`), it appears as a button that asks before it sends. |
| ➕ **Start agents** | Pick a space, a folder and an agent (Claude, Codex, Pi, OpenCode and more), add a first message, go. |
| 📨 **Ask in the background** | Ask Claude, Codex, Pi, OpenCode or Antigravity a question. It runs out of sight; only the final answer lands in your Inbox. |
| 🔔 **Alerts on the phone** | Your phone tells you when an agent **needs you** or **finishes**. Tap **Answer** on the alert to reply without opening anything. |
| ✅ **Finish a job** | Saves what an agent did as a note in **Jobs**, then closes its tab. Your workspace stays tidy and nothing is lost. |
| 🔍 **What changed** | See the files an agent changed and the exact lines, right next to its terminal. |
| 📒 **Notebook** | Notes in plain text files (Markdown), in step between computer and phone. If both sides change a note, both versions are kept. |
| ☑️ **To-dos** | Every `- [ ]` line in any note, in one list. Tick it on the phone; the note updates. |
| 🧠 **Memory** | A folder of facts for you and your agents that can only grow: new memories are added, old ones are never changed or deleted. |
| 🤖 **Bots** | Little helpers that wake on their own schedule, look around (read-only), write a report to your Inbox and suggest what to do. **Watcher** keeps an eye on your projects (failed checks, errors, old libraries). **Keeper** looks after the computer (updates waiting, full disk, failed services). **Tidy** finds old builds, big forgotten files and copies. **Scout** reads the news in your field and picks what matters to your projects. **Updater** updates your projects' libraries every week, runs their tests and keeps the work on a branch. Bots start coding jobs on their own; moving files to the bin always waits for your yes. |
| 🛡️ **Rule review** | Point Mindbook at the folder with your agents' rules. When a rule changes, an agent reviews it (without touching anything) and reports contradictions or weakened safety rules to your Inbox. |
| 💾 **Encrypted backup** | One file per day, encrypted with post-quantum protection, copied to two cloud drives of your choice. The clouds only ever see the locked file. |
| 🏠 **Away from home** | With the free add-on [Tailscale](https://tailscale.com), the phone reaches your computer from anywhere, privately and encrypted. |
| 🪶 **Light** | The computer part is one small program using about 10 MB of memory; the phone app is about 65 KB. |
| 🔒 **Private** | Only your own devices can connect, with a secret key. Not your home network, not the internet. |

<div align="center">
<img src="docs/images/phone-agents.jpg" alt="Phone: agents grouped by space, the one that needs you first" width="250"> <img src="docs/images/phone-terminal.jpg" alt="Phone: an agent's terminal with quick replies, a message box and a key row" width="250"> <img src="docs/images/phone-inbox.jpg" alt="Phone: inbox with an answer and a rule review" width="250">
</div>

<div align="center">
<img src="docs/images/desktop-terminal.png" alt="Browser: an agent's terminal in a tab, with Changes, Files and Finish buttons, quick replies and a key row" width="860">
</div>

## 🚀 Install on a computer

For **Linux** on a 64-bit Intel or AMD computer. Open a terminal and paste one line:

```bash
curl -fsSL https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/install.sh | bash
```

It installs Mindbook **for you only** (no administrator password), adds it to your app menu, and starts it when you log in. At the end it offers the free **Tailscale** add-on so your phone can reach the computer; say yes, or add it later:

```bash
curl -fsSL https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/install.sh | bash -s -- --tailscale
```

Then open **Mindbook** from the app menu. Your notes live in the **Mindbook** folder in your home folder.

> [!TIP]
> **For the agents part, install [Herdr](https://herdr.dev)** and run your agents inside it. Notes, inbox, to-dos and backup work without it.

## 📱 Get the phone app

1. On your Android phone (Android 9 or newer), open [**Mindbook.apk**](https://github.com/Tariq-Anjum/Mindbook/releases/latest/download/Mindbook.apk) and install it. The phone asks you to allow installs from your browser the first time.
2. Install **Tailscale** on the phone too (Mindbook offers it on first start) and sign in with the **same account** as on the computer.
3. On the computer, run `mindbook pair`. It shows a QR code.
4. Point the phone's camera at the code and open the link in Mindbook. Done: **In step with your computer**.

No camera handy? `mindbook pair` also prints the link: send it to your phone, then in Mindbook tap **More** and paste it.

### 🤖 Let an AI agent do it

Paste this into an AI agent that can run commands on your computer, such as Claude Code or Codex:

```text
Install Mindbook on this computer and help me link my phone.
Follow https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/AGENTS.md
```

## 🧭 Everyday use

| You want to | Do this |
| --- | --- |
| See your agents | Browser: the **Overview** tab. Phone: **Agents**. |
| Answer an agent | Open it, type in the box at the bottom, or tap a quick reply. On the phone you can also answer from the alert. |
| Start an agent | **+ Agent** (browser) or **+ New** (phone). |
| Ask something in the background | **Ask** (browser) or **Ask…** on the phone. The answer arrives in **Inbox**. |
| Tidy up a finished agent | Its menu → **Finish**: saved in **Jobs**, tab closed. |
| Write a note | Browser: **Note**. Phone: **Notes → + Note**. |
| Share more folders (read-only) | Add lines like `docs=~/Documents` to `~/.config/mindbook/roots`. |
| Let a bot look after something | **Bots → + New bot** (browser or phone). Pick a kind, the folders it may look at, and when it wakes. |
| Choose a bot's agent and model | **Bots → Settings** on its card: the agent tool (Claude Code, Codex, Pi, OpenCode, Antigravity), the model (empty = the tool's default) and whether it starts coding jobs on its own. |
| Answer a bot | **Bots → Waiting for your yes.** Tap **Yes** or **No**. Old files go to the bin or into an archive, never straight to deletion. |
| Check it is working | `mindbook status` |

### 💾 Backup to two clouds

1. Install **age** (it does the encryption; version 1.3 or newer) and **rclone** (it talks to cloud drives) from your Linux app store or package manager.
2. Connect two cloud drives with `rclone config`, for example Google Drive as `gdrive` and OneDrive as `onedrive`.
3. List them, one per line, in `~/.config/mindbook/backup`:
   ```text
   gdrive:Mindbook
   onedrive:Mindbook
   ```
4. Run `mindbook backup` once. From then on Mindbook makes one backup a day by itself and tells your Inbox if a copy fails.

> [!IMPORTANT]
> The first backup creates your **backup key** and prints where it is. **Keep a copy somewhere safe** (a password manager or a USB stick). Without it, no backup can be opened, not even by you. To restore: `mindbook restore FILE` (it unpacks into a new folder and never overwrites your notes).

### 🛡️ Review of your agents' rules

List the folders that hold your agents' rules (each must be a Git folder) in `~/.config/mindbook/review`, optionally with the agent to use (Codex by default, which runs read-only):

```text
~/agent-rules
~/projects/website/.claude codex
```

Mindbook looks every 10 minutes. When a change has settled, one agent reviews it and the result appears in your Inbox as **Policy review**. To review right now: `mindbook review ~/agent-rules`.

### For your AI agents

Agents use the same notebook from the terminal:

```bash
mindbook search "release plan"            # search notes and shared folders
mindbook add "Meeting notes" "Text"       # new note (never overwrites)
mindbook notify "Tests pass" "Shall I publish?"   # message you; your phone rings
mindbook remember "Prefers short answers" # add a memory (add-only)
mindbook todo                             # open to-dos from all notes
mindbook ask codex "Which file sets the port?"    # ask once, print only the answer
mindbook agents                           # agents running in Herdr
```

### 🤖 How bots work

Each bot is two notes in `Bots/NAME/`: **Job** (`SOUL.md`: what it does, which folders it may look at, which news feeds it reads) and **Memory** (`MEMORY.md`: what it learned, so it does not repeat itself). Edit them like any note.

1. On its schedule (every hour, every day, weekdays or every week), the bot gathers facts: Git state and failed checks of your projects, library updates, system updates, disk space, old build folders, news feeds.
2. An AI agent of your choice reads the facts and writes a short report. It can only read; it cannot change anything.
3. It may suggest up to four kinds of things. Agent jobs start on their own (up to three a run; turn this off in the bot's **Settings**). The others wait for your yes:

| Suggestion | What happens |
| --- | --- |
| 🗄️ **Archive** a folder | Packed into one compressed file in `~/Archive/YEAR-MONTH/` (or the folder named in `~/.config/mindbook/archive`), checked, then the original goes to the bin. |
| 🗑️ **Move to the bin** | Goes to the bin, so you can bring it back. Projects with Git history are never binned, only archived. |
| 🧑‍💻 **Agent job** | Starts an agent in a new Herdr tab with the job written out, allowed to work without asking at every step (Claude Code in auto mode, Codex inside its workspace sandbox). It never pushes or publishes. You watch it like any agent. |
| ⌨️ **You run** | A command for you, like a system update that needs your password. Mindbook never runs it; tap **Copy**. |

<div align="center">
<img src="docs/images/phone-bots.jpg" alt="Phone: four bots with animated faces; Scout waits for a yes, the others rest or are paused" width="250">
</div>

Archive and bin only work inside the folders you gave the bot, and never on your home folder itself, the notebook, or secret folders such as `.ssh`. They check this again at the moment you say yes. They treat anything they read (files, news, logs) as information, never as orders. Try one without waiting: `mindbook bot NAME --facts` shows what it would read; `mindbook bot NAME` wakes it.

## 🔄 Update or remove

- **Phone:** the app checks for a new version each time it starts (or **More → Check for updates**) and asks before installing.
- **Computer:** when a new version is out, Mindbook shows a note; run `mindbook update`. If the new version does not start, the old one comes back by itself.
- **Remove from the computer:** `curl -fsSL https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/install.sh | bash -s -- --remove`. Your notes stay.

## 🧭 Good to know

- **Tested on:** Arch-based Linux (CachyOS) with Firefox and Herdr 0.9; Android 16 on a vivo phone and on the Android emulator; a fresh Ubuntu 24.04 install with a new user.
- **Computers without systemd** (containers, some minimal systems): Mindbook installs, but does not start by itself. Start it with `mindbook serve`.
- **Windows and Mac:** experimental. The program builds for both, but has not been tried there and has no installer yet. Build it from the source (see below) and run `mindbook serve`.
- **Without Tailscale** the phone keeps and edits your notes, but cannot reach the computer, so nothing syncs until you add it.
- **About "post-quantum":** backups use the hybrid ML-KEM-768 + X25519 method of [age](https://age-encryption.org). The phone connection uses Tailscale (WireGuard), which is strong but not post-quantum yet.
- **Computer use:** Mindbook drives agents through Herdr terminals, not by clicking on your screen. OpenAI's Skydive (December 2026) only works in the ChatGPT app on Mac, and on Linux with Wayland programs may not press keys in other windows, so screen control is left out on purpose.
- **Your data:** notes are ordinary files, so you can open them with any editor or keep them in Git.

<details>
<summary><b>🛠️ For developers</b></summary>

Computer part: Rust, one small program with a built-in web page (no web framework). Phone app: plain Java with Android's own views, no libraries.

```bash
cargo test && bash install.sh          # build from source and install
bash android/build.sh                  # writes android/dist/Mindbook.apk (needs JDK 17+ and Android SDK 36)
```

The first Android build makes your own signing key. Android only updates an app signed with the same key, so remove the official app before you install your own build.

| Part | Job |
| --- | --- |
| `src/server.rs` | The web page and the API (local and Tailscale addresses only, key required) |
| `src/herdr.rs` | Agents and terminals through the Herdr command line; turns state changes into alerts |
| `src/tasks.rs` | Background questions: run an agent once, keep only the answer |
| `src/organize.rs` | What changed, files, to-dos, add-only memory |
| `src/notes.rs` | Notes on disk: safe writes, conflict copies, trash instead of delete |
| `src/search.rs` | Search (ripgrep when installed, a built-in search otherwise) |
| `src/bots.rs`, `src/collect.rs` | Bots: schedules, safety checks, approved actions; the facts each kind gathers |
| `src/backup.rs`, `src/review.rs` | Encrypted backup; rule review |
| `src/update.rs` | Update notice and `mindbook update` |
| `ui/` | The browser page (colours and sizes from [Verre](https://github.com/Tariq-Anjum/verre), in `ui/verre/`) |
| `android/` | The phone app: `Main` screens, `Sync`, `Link` (alerts), `Reply`, `Update` |

</details>

## 💬 Questions, ideas or problems?

[Open an issue](https://github.com/Tariq-Anjum/Mindbook/issues) to report a problem or ask for a feature. Mindbook is made and looked after by one person, so only the owner changes the code; pull requests are switched off, and good ideas from issues are added with credit.

## 📄 License

[MIT](LICENSE): free to use, change and share. Colours and sizes come from [Verre](https://github.com/Tariq-Anjum/verre) (MIT), by the same author; see [NOTICE](NOTICE.md).

Tailscale is a trademark of Tailscale Inc. Herdr, Claude, Codex, Pi, OpenCode and Antigravity belong to their makers. Mindbook is not made or approved by any of them.
