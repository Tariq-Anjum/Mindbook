# Mindbook: notes for AI agents

You are helping a person install or use Mindbook. Ask before anything that needs `sudo`; never print the key in `~/.local/state/mindbook/token` or the link from `mindbook url` / `mindbook pair` into logs, chats or files.

## Install on Linux (this user only, no sudo)

```bash
curl -fsSL https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/install.sh | bash
mindbook status        # expect: running on port N
```

- Needs: x86_64 Linux with systemd (user services), `curl`, `tar`, `sha256sum`. It installs `~/.local/bin/mindbook`, an app-menu entry and the user service `mindbook.service`.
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
mindbook update                  # newest release; rolls back if it fails
```

Notes are plain Markdown in `~/Mindbook`. Extra read-only folders: lines `name=/path` in `~/.config/mindbook/roots`.
