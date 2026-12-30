# Changelog

Changes per version. The GitHub release of a version shows its part of this file.

## 0.2.0

Fixes from a security audit; new: the staff login (with the new [ChronusCore](https://github.com/Petaki224/Chronus-Core)) and a fixed server name per account. An existing setup keeps working. For the staff login, add ChronusCore to the servers and update [ChronusBridge](https://github.com/Petaki224/Chronus-Bridge) on modded servers to 0.2.0, after Chronus.

**New**
- Staff login: `/staff register`, `/staff login`, `/staff logout`, `/staff resetpass <player>`. With ChronusCore on a server, staff have only a regular player's rights (and no op) until they log in. The password is asked in chat and reaches no server, player or log; kept as a PBKDF2 hash in `staff.tsv`. `[staff]` in `chronus.toml`: on for 1.2.5 clients, off for 1.3+ (can be turned on), 10-minute login, passwords of 5+ characters, and `disable-staff-warning` for the start-up warning that 1.2.5 sends the password unencrypted. Too many wrong passwords lock `/staff login` for a while (`[staff]` in `chronus_advanced.toml`: 5 tries, 15 minutes).
- Console command `staff resetpass <player>` (Chronus now reads its standard input; in Docker: `stdin_open` + `tty`, `docker attach`).
- Each account keeps one name on the servers (`players.tsv`): a player who renames keeps their inventory, homes and rank; someone who takes a freed name gets a name of their own (`Steve_2`); going from offline to online mode keeps everyone's data. Chat, the player list and the name above the head show the current name.
- `chronus_advanced.toml`: limits, timeouts and checks most networks never need to change. Hidden by default: set `selfmanage_advanced_settings = true` in `chronus.toml` to manage them. Chronus then creates the file, with every setting explained. Set back to `false`: the defaults come back, and the file is kept.
- Limits on connections: in total, per IP address, and new logins per IP per minute.
- Limits on Mojang checks at the same time (in total and per IP), with a timeout.
- A login must finish within 30 seconds, and may send at most 256 packets / 1 MiB before the player is on a server.
- Rules for player names, each on or off: length, control characters, a character blacklist, an optional whitelist, names of only dots.
- `[legacy-clients] blocked-names`: names (staff) that may only join with 1.3 or newer, against the 1.2.5 login weakness.
- `guarded-servers`: on these servers `/server` is refused until ChronusPortals checks permissions, so it cannot be used in the moment right after a join.
- `trusted-sorters`: with `proxy-protocol = true`, only these addresses may send a PROXY header.
- Players are kicked with a message when Chronus stops, and Chronus waits up to 3 seconds for them.
- A 1-second wait between two typed `/server <name>` or `/hub` commands (portals and the way back after a kick do not wait).
- A clear warning block at every start in offline mode, and a clear error block naming the setting when the config is wrong.

**Changed**
- Players are checked with Mojang's `hasJoined` instead of `checkserver.jsp`; it also gives the account id (for the fixed server name). Tested with a real account on a 1.2.5 and a 1.6.4 client.
- Link with ChronusBridge: version 2 (`/staff` and the capture of a typed password); version 1 bridges still work, without the staff login on their server.

**Fixed**
- A client could reach a 1.3+ server under another name by sending a second handshake right after Chronus had logged it in there.
- A client could send messages on the `Chronus` channel as if they came from Chronus.
- A client that stops reading is closed after 60 seconds without progress, and a kick that cannot be delivered closes the connection after 5 seconds.
- Packets and bridge frames are limited in size (16 MiB from a server, 1 MiB from a client) instead of buffered without limit.
- A broken compressed chunk could keep a network thread busy forever.
- Block action and entity state were kept across worlds; now cleared on a login or a dimension change.
- Several buffer leaks on errors; network text in the log is escaped (no fake log lines).
- `/server` lines over 100 characters go to the server as chat.

**Security and build**
- Netty 4.1.142 (fixes CVE-2026-55851 and CVE-2026-44893 in the PROXY protocol decoder).
- All Maven plugins pinned to fixed versions.
- GitHub workflow: the build job may only read; only the release job, for tags, may write. The release text comes from this file.

**Docs**
- README: advanced settings, shutdown kick, cooldown, guarded servers, trusted sorters, the 1.2.5 login weakness, and a stronger warning to keep the servers private (other containers on the same Docker network count too).
- README: staff login, player names, ChronusCore, the console, `/data` for `players.tsv` and `staff.tsv`, link versions, and `hasJoined` in the authentication part.

## 0.1.0

First release.
