# Mindbook: notes for AI agents

You are helping a person install or use Mindbook. Ask before anything that needs `sudo`; never print the key in `~/.local/state/mindbook/token` or the link from `mindbook url` / `mindbook pair` into logs, chats or files.

## Install on Linux (this user only, no sudo)

```bash
curl -fsSL https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/install.sh | bash
mindbook status        # expect: running on port N
```

- Needs: x86_64 Linux, `curl`, `tar`, `sha256sum`. It installs `~/.local/bin/mindbook`, an app-menu entry and, where systemd user services exist, `mindbook.service`. Without systemd it says so; start it with `mindbook serve`.
- Agents and terminals need Herdr (https://herdr.dev). Optional: `rg` (faster search), `age` 1.3+ and `rclone` (backup).
- A second person on the same computer runs the same line as themselves; they get the next free port.
- At the end the installer offers Tailscale (needs sudo; it asks on the terminal). In a non-interactive shell it skips; later: `curl -fsSL https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/install.sh | bash -s -- --tailscale`.
- Remove: `curl -fsSL https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/install.sh | bash -s -- --remove` (notes in `~/Mindbook` stay).

## Link an Android phone

1. The person installs https://github.com/Tariq-Anjum/Mindbook/releases/latest/download/Mindbook.apk and the Tailscale app, signed in to the same Tailscale account as the computer.
2. Run `mindbook pair` **in the person's own terminal** (it shows a QR code holding the secret link). They scan it and open it in Mindbook.

## Use it

```bash
mindbook search WORDS            # notes and shared read-only folders
mindbook read PATH               # print a note
mindbook add TITLE [TEXT|-]      # new note in Notes/, never overwrites
mindbook notify TITLE [TEXT|-]   # message the person; their phone shows it with an Answer button
mindbook agents                  # agent tabs (needs Herdr)
mindbook ask TOOL WORDS          # ask claude|codex|pi|opencode|agy once; prints only the answer
mindbook remember TITLE [TEXT|-] # add to Memory/ (add-only: never edit or delete memories)
mindbook todo                    # open "- [ ]" items from all notes
mindbook backup                  # encrypted (age, post-quantum) backup, copied to rclone remotes in ~/.config/mindbook/backup
mindbook restore FILE [DIR]      # unpack a backup into a new folder
mindbook review FOLDER [TOOL]    # read-only AI review of rule changes in a git folder
mindbook update                  # newest release; rolls back if it fails
mindbook bots | bot NAME [--facts]  # list bots and waiting suggestions; wake one (or only show its facts)
```

Notes are plain Markdown in `~/Mindbook`. `Memory/` is add-only; `Jobs/` holds finished agent sessions; `Inbox/` holds messages and answers. The backup key is `~/.local/state/mindbook/backup-key.txt`: never print or upload it; tell the person to keep a copy safe. Extra read-only folders: lines `name=/path` in `~/.config/mindbook/roots`. Bot agent jobs may start on their own (per-bot setting); archive, bin and run-yourself suggestions act only after the person says yes in the app; never approve them yourself.
