<div align="center">

<img src="ui/icon.svg" alt="Mindbook" width="120">

# Mindbook

### One notebook for you and your AI agents, on your computer and your phone.

![Free](https://img.shields.io/badge/price-free-06B6D4?style=for-the-badge)
![No account](https://img.shields.io/badge/account-none-6366F1?style=for-the-badge)
![Linux and Android](https://img.shields.io/badge/Linux%20%2B%20Android-ready-D946EF?style=for-the-badge)
![MIT License](https://img.shields.io/badge/license-MIT-FB7185?style=for-the-badge)

[**🚀 Install on a computer**](#-install-on-a-computer) · [**📱 Get the phone app**](https://github.com/Tariq-Anjum/Mindbook/releases/latest/download/Mindbook.apk) · [**🤖 Let an AI do it**](#-let-an-ai-agent-do-it)

<img src="docs/images/desktop-note.png" alt="Mindbook in the browser: folders on the left, two notes open in tabs" width="860">

</div>

## 📓 What is this?

Mindbook is a notebook. Your notes are plain text files (Markdown) in one folder on your computer, called **Mindbook**. You read and write them in your browser, or in the Mindbook app on your phone, and both stay in step.

It is also a meeting place for **AI agents** (helpers such as Claude Code or Codex that work in a terminal). They can save notes, search everything, and send you a message. Your phone shows it, and you can answer from the notification.

## 👋 Who is it for?

For anyone who keeps notes and works with AI agents, and wants both in one calm place that belongs to them: no cloud account, no subscription, no tracking.

## ✨ What can it do?

| | |
| --- | --- |
| 🗂️ **Folders and tabs** | Your notes in folders on the left; open several at once, each in its own tab. |
| 📱 **Phone app** | Browse folders, read, write and **Save**. It works without a connection and catches up later. |
| 🔄 **Always in step** | Change a note on the phone or the computer; the other side updates within seconds. If both changed it, Mindbook keeps **both** versions. Nothing is lost. |
| 🔔 **Messages from agents** | An agent says "the tests pass, shall I publish?" and your phone rings. Tap **Answer** to reply without opening anything. |
| 🖥️ **See your agents** | Watch what each agent is doing and send it a message, from the browser or the phone. |
| 🔎 **Search everything** | Notes, plus any folders you share read-only, such as your agents' past sessions. |
| 💾 **Save a copy** | On the phone, save any file to Downloads (or any folder) or share it. |
| 🏠 **Away from home** | With the free add-on [Tailscale](https://tailscale.com), the phone reaches your computer from anywhere, privately and encrypted. |
| 🔄 **Updates itself** | The phone app checks here on GitHub, shows what is new and asks before installing. The computer tells you, and `mindbook update` does it. |
| 🪶 **Tiny** | The phone app is about 60 KB; the computer part is under 1 MB and uses a few MB of memory. |
| 🔒 **Private** | Only your own devices can connect, with a secret key. Not your home network, not the internet. Nothing is sent anywhere else. |

<div align="center">
<img src="docs/images/phone-home.jpg" alt="Phone app home: date, time and sync state" width="250"> <img src="docs/images/phone-files.jpg" alt="Phone app Files: My notes and folders shared from the computer" width="250"> <img src="docs/images/phone-note.jpg" alt="Phone app editing a note, with a Save button" width="250">
</div>

## 🚀 Install on a computer

For **Linux** on a 64-bit Intel or AMD computer (Arch, Fedora, Ubuntu, Debian and others that use systemd). Open a terminal and paste one line:

```bash
curl -fsSL https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/install.sh | bash
```

It installs Mindbook **for you only** (no administrator password), adds it to your app menu, and starts it when you log in. At the end it offers the free **Tailscale** add-on so your phone can reach the computer; say yes, or add it later:

```bash
curl -fsSL https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/install.sh | bash -s -- --tailscale
```

Then open **Mindbook** from the app menu. Your notes live in the **Mindbook** folder in your home folder.

> [!TIP]
> **Another person on the same computer?** They run the same line while logged in as themselves. Each person gets their own notebook, key and address.

## 📱 Get the phone app

1. On your Android phone (Android 9 or newer), open [**Mindbook.apk**](https://github.com/Tariq-Anjum/Mindbook/releases/latest/download/Mindbook.apk) and install it. The phone asks you to allow installs from your browser the first time.
2. Install **Tailscale** on the phone too (Mindbook offers it on first start) and sign in with the **same account** as on the computer.
3. On the computer, open a terminal and run `mindbook pair`. It shows a QR code.
4. Point the phone's camera at the code and open the link in Mindbook. Done: **In step with your computer**.

No camera handy? `mindbook pair` also prints the link: send it to your phone, then in Mindbook tap **⋯** on Home → **Settings** and paste it.

### 🤖 Let an AI agent do it

Paste this into an AI agent that can run commands on your computer, such as Claude Code or Codex:

```text
Install Mindbook on this computer and help me link my phone.
Follow https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/AGENTS.md
```

## 🧭 Everyday use

| You want to | Do this |
| --- | --- |
| Write a note | Browser: **New note**. Phone: **Files → My notes → New**. |
| Save | It saves by itself after a moment; on the phone you can also tap **Save**. |
| Keep a file | Phone: open it, tap **⋯ → Save a copy to phone** or **Share**. |
| Read agent messages | **Inbox** (the tray icon). |
| Share more folders | Add lines like `docs=~/Documents` to `~/.config/mindbook/roots`. They show up read-only. |
| Check it is working | `mindbook status` |

### For your AI agents

Agents use the same notebook from the terminal:

```bash
mindbook search "release plan"        # search notes and shared folders
mindbook add "Meeting notes" "Text"   # new note (never overwrites)
mindbook notify "Tests pass" "Shall I publish?"   # message you; your phone rings
mindbook agents                       # agents running in Herdr
```

Replies from the phone go back to the agent that asked, when the agent runs inside **Herdr**, a terminal workspace for AI coding agents.

## 🔄 Update or remove

- **Phone:** the app checks for a new version each time it starts (or **Settings → Check for updates**) and asks before installing.
- **Computer:** when a new version is out, Mindbook shows a note; run `mindbook update`. If the new version does not start, the old one comes back by itself.
- **Remove from the computer:** `curl -fsSL https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/install.sh | bash -s -- --remove`. Your notes stay.

## 🧭 Good to know

- **Tested on:** Arch-based Linux (CachyOS) with Firefox, and a vivo phone with Android 16, at home and away over mobile data.
- **Agents panel:** seeing and messaging agents needs **Herdr**. Notes, search and messages work without it.
- **Windows and Mac:** not ready yet. The browser page works on any computer that can reach a Linux machine running Mindbook.
- **Without Tailscale** the phone keeps and edits your notes, but cannot reach the computer, so nothing syncs until you add it.
- **Your data:** notes are ordinary files, so you can back them up, put them in Git or open them with any editor.
- **Still planned:** encrypted backup to two cloud drives, a box to hand a task to an agent and get only the result back, and automatic AI review of changes to important notes.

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
| `src/notes.rs` | Notes on disk: safe writes, conflict copies, trash instead of delete |
| `src/search.rs` | Search and read-only shared folders |
| `src/agents.rs` | Talks to Herdr |
| `src/update.rs` | Update notice and `mindbook update` |
| `ui/` | The browser page (the glass look comes from [Verre](https://github.com/Tariq-Anjum/verre), copied into `ui/verre/`) |
| `android/` | The phone app: `Main` screens, `Sync`, `Link` (messages), `Update` |

</details>

## 💬 Questions, ideas or problems?

[Open an issue](https://github.com/Tariq-Anjum/Mindbook/issues): report a problem or ask for a feature. Mindbook is made and looked after by one person, so only the owner changes the code; pull requests are switched off, and good ideas from issues are added with credit.

## 📄 License

[MIT](LICENSE): free to use, change and share. The glass look comes from [Verre](https://github.com/Tariq-Anjum/verre) (MIT), by the same author; see [NOTICE](NOTICE.md).

Tailscale is a trademark of Tailscale Inc. Mindbook is not made or approved by Tailscale, Anthropic, OpenAI or Google.
