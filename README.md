<p align="center"><img src="Chronus.jpg" alt="Chronus" width="200"></p>

# Chronus

**A proxy for legacy Minecraft clients: Velocity for 1.2.5 – 1.6.4.** Chronus puts the servers of a network behind one address. Players on any pre-netty version of Minecraft (1.2.5 up to 1.6.4) join, and move between the servers with `/server`, without reconnecting. The servers can run any of those versions, vanilla or modded (Forge, Tekkit, FML modpacks).

> **Status: early development.** Translation of 1.3–1.6.4 clients to a 1.2.5 server is tested with real clients. Switching between servers of every version, with and without mods, is tested with test clients (vanilla, Forge 1.2.5 and FML 1.4.7 / 1.5.2 / 1.6.4 clients against Tekkit, Tekkit Lite, Hexxit and Tekkit 1.6.4 servers); tests with real modded clients are still to come. See the [roadmap](#roadmap).

## Contents

- [Features](#features)
- [What you get](#what-you-get)
- [Quick start](#quick-start)
- [Chronus (the proxy)](#chronus-the-proxy)
  - [Requirements](#requirements) · [Installation](#installation) · [Configuration](#configuration) · [Preparing the servers](#preparing-the-servers) · [Commands](#commands) · [Permissions](#permissions) · [Staff login](#staff-login) · [Player names](#player-names) · [Plugin messaging API](#plugin-messaging-api)
- [Plugins](#plugins)
  - [ChronusBridge](#chronusbridge): needed on modded servers
  - [ChronusCore](#chronuscore): server toolbox for chronus proxy
  - [ChronusPortals](#chronusportals): portals to other servers
- [Behind a sorter](#behind-a-sorter): one port for legacy and modern clients
- [How it works](#how-it-works)
- [Building from source](#building-from-source)
- [Project layout](#project-layout)
- [Roadmap](#roadmap)
- [Known limitations](#known-limitations)
- [License](#license)

## Features

- **One address, many servers:** players join once and move between servers with `/server <name>` and `/hub`, without reconnecting.
- **Every legacy client:** 1.2.5, 1.3.x, 1.4.x, 1.5.x and 1.6.x clients can all join. Newer clients are translated down to 1.2.5, so a 1.2.5 hub lets everybody in.
- **Any server version, vanilla or modded:** each server can run any version from 1.2.5 to 1.6.4. Chronus finds out by itself what each one runs.
- **Mods without per-mod code:** modded servers (Forge, FML, Tekkit, MCPC+) only need one server-side jar, [ChronusBridge](#chronusbridge). It works with any mod. Clients need nothing.
- **Vanilla needs nothing:** vanilla and CraftBukkit servers work behind Chronus as they are.
- **Authentication at the proxy:** Chronus checks players with Mojang's legacy session service, the way Velocity and BungeeCord do. Backends run in offline mode.
- **Server list:** Chronus answers server list pings in the right format for every client version.
- **Staff login:** with [ChronusCore](#chronuscore) on the servers, staff only get their staff rights (and op) after `/staff login` and a password that Chronus asks for. A taken-over staff account is then just a regular player. See [Staff login](#staff-login).
- **Names stay with the account:** a player who renames keeps their inventory, homes and rank on every server, because each account keeps the name it first had there. Everyone sees the new name. See [Player names](#player-names).
- **Portals:** with [ChronusPortals](#chronusportals), a box of water on the hub sends whoever walks in to another server.
- **Works next to a modern network:** with a small sorter in front, legacy and modern (1.7+) clients can share one public port.

## What you get

Each jar is a download on the releases page of its own repository:

| File | Download | Goes where | Needed |
|---|---|---|---|
| `chronus.jar` | [Chronus releases](https://github.com/Petaki224/Chronus/releases) | anywhere; run it with Java 21 | always: this is the proxy |
| `ChronusBridge.jar` | [ChronusBridge releases](https://github.com/Petaki224/Chronus-Bridge/releases) | each **modded** server: `plugins/` on Bukkit-based servers (Tekkit, MCPC+), `mods/` on Forge/FML servers without Bukkit; never both | only on modded servers |
| `ChronusCore.jar` | [ChronusCore releases](https://github.com/Petaki224/Chronus-Core/releases) | every server where staff should log in: `plugins/` on CraftBukkit and Bukkit-based servers (Tekkit, MCPC+), `mods/` on Forge/FML servers without Bukkit; never both | only if you want the [staff login](#staff-login) |
| `ChronusPortals.jar` | [ChronusPortals releases](https://github.com/Petaki224/Chronus-Portals/releases) | `plugins/` of the server with the portals (usually the hub) | only if you want portals |

GitHub shows the SHA-256 of each download on the releases page.

## Quick start

1. **Get the servers ready.** On every server behind Chronus, set `online-mode=false` in `server.properties`, and on CraftBukkit-based servers set `connection-throttle: -1` in `bukkit.yml`. Make sure players cannot reach the servers directly (see [Preparing the servers](#preparing-the-servers)).
2. **Modded servers:** put `ChronusBridge.jar` in `plugins/` (CraftBukkit, Tekkit, MCPC+) or `mods/` (Forge, FML).
   **Staff login (optional):** put `ChronusCore.jar` in `plugins/` (CraftBukkit, Tekkit, MCPC+) or `mods/` (Forge, FML) of each server (see [Staff login](#staff-login)).
3. **Start Chronus once** to create its config:
   ```
   java -jar chronus.jar
   ```
4. **List your servers** in the new `chronus.toml`:
   ```toml
   default-server = "hub"

   [servers]
   hub = "127.0.0.1:25566"
   tekkit = "127.0.0.1:25567"
   ```
5. **Start Chronus again.** It logs what it found on each server:
   ```
   Server hub: Minecraft 1.2.5, no ChronusBridge
   Server tekkit: Minecraft 1.2.5, with ChronusBridge
   ```
6. **Join** on Chronus's address (port 25565 by default) and type `/server` to see the servers.

---

## Chronus (the proxy)

### Requirements

- To run `chronus.jar` yourself: **Java 21** or newer. With Docker you need no Java of your own: the Chronus image brings it.
- One or more Minecraft servers, 1.2.5 – 1.6.4, that Chronus can reach. They can run on the same machine or elsewhere.
- Players use the normal client of their version. Players on a modded server need the matching modded client, as they would without Chronus.

### Installation

#### As a jar

```
java -jar chronus.jar
```

The first start writes `chronus.toml` in the working directory, with a comment for every setting. Edit it (see [Configuration](#configuration)) and start Chronus again. Run it in `screen`, `tmux`, a systemd service or similar to keep it running.

#### With Docker

```
docker pull ghcr.io/petaki224/chronus:beta
docker run -d --name chronus -p 25565:25565 -e CHRONUS_SERVERS="hub=192.168.1.10:25565" ghcr.io/petaki224/chronus:beta
```

`beta` is the latest release; use a version tag such as `0.1.0` to stay on one version. To keep `chronus.toml` outside the container, see the end of the next section.

#### With Docker Compose

```yaml
services:
  chronus:
    build: ./chronus
    environment:
      CHRONUS_SERVERS: "hub=legacy-hub:25565"
    ports:
      - "25565:25565"
    depends_on:
      - legacy-hub
    restart: unless-stopped

  legacy-hub:
    # 1.2.5 servers need Java 8. Pinned as tag@digest, so a rebuild never changes the runtime.
    image: eclipse-temurin:8u514-b01-jre@sha256:cba57bb506447fab0e462a01b9ef71b511a0c5cd182c5b05834702daa23cebff
    working_dir: /server
    command: ["java", "-Xmx1G", "-jar", "minecraft_server.1.2.5.jar", "nogui"]
    stdin_open: true
    volumes:
      - ./legacy-hub:/server
    restart: unless-stopped
```

Put `minecraft_server.1.2.5.jar` in `./legacy-hub`. Mojang still hosts it; the download link and sha1 are in the version manifest at `piston-meta.mojang.com`. Set `online-mode=false` in the hub's `server.properties`. More servers go in the same list: `CHRONUS_SERVERS: "hub=legacy-hub:25565,tekkit=tekkit:25565"`. Then run:

```
docker compose up -d --build
docker logs -f chronus
```

Do not publish the servers' ports: players should only reach them through Chronus. In the example only Chronus has a published port; the servers are reachable only on the Docker network.

The Chronus image builds on pinned base images (`maven:3.9.16-eclipse-temurin-21` and `eclipse-temurin:21.0.13.1_2-jre`, each with its digest, see the `Dockerfile`). To move to a newer Java or Maven, change the tag and the digest there together.

To keep `chronus.toml` outside the container, mount a folder on `/data`, e.g. `./chronus-data:/data`, and run the container as the folder's owner (`user: "1000:1000"`) so Chronus can write the file there. Do this for any real network: Chronus also keeps `players.tsv` ([player names](#player-names)) and `staff.tsv` ([staff passwords](#staff-login)) there, and without the folder they are gone when the container is made anew.

To type [console commands](#console) into Chronus in a container, give it a console (`stdin_open: true` and `tty: true` in Compose, `-it` with `docker run`) and attach to it with `docker attach chronus`. Leave again with Ctrl+P, Ctrl+Q; Ctrl+C would stop Chronus.

### Configuration

Chronus reads `chronus.toml` from its working directory (`/data` in the Docker image). If the file does not exist, Chronus writes the default one. Each setting can also be given as an environment variable, which wins over the file. That is handy with Docker Compose.

| `chronus.toml` | Environment variable | Default | Meaning |
|---|---|---|---|
| `bind` | `CHRONUS_BIND` | `0.0.0.0:25565` | address Chronus listens on |
| `[servers]` | `CHRONUS_SERVERS` | `hub = "legacy-hub:25565"` | the servers, by name: `name = "host:port"` in the file, `name=host:port,name=host:port` in the variable. No versions: Chronus finds them out |
| `default-server` | `CHRONUS_DEFAULT_SERVER` | `hub` | where players arrive, where `/hub` goes, and where players go back to when a server kicks them; one of the names under `[servers]` |
| `online-mode` | `CHRONUS_ONLINE_MODE` | `true` | authenticate players with Mojang. `false` lets anyone join with any name: local testing only. Chronus then logs a warning at every start |
| `motd` | `CHRONUS_MOTD` | `Chronus legacy hub` | description in the server list; colour codes (`§`) work for 1.4+ clients |
| `max-players` | `CHRONUS_MAX_PLAYERS` | `100` | maximum shown in the server list |
| `proxy-protocol` | `CHRONUS_PROXY_PROTOCOL` | `false` | every connection starts with a PROXY protocol header (v1 or v2) from a sorter, which gives Chronus the player's real address. Connections without it are closed, so only the sorter may reach Chronus |
| `selfmanage_advanced_settings` | `CHRONUS_SELFMANAGE_ADVANCED_SETTINGS` | `false` | `true`: read the [advanced settings](#advanced-settings) from `chronus_advanced.toml`. `false`: use the built-in defaults |

A full example:

```toml
bind = "0.0.0.0:25565"
default-server = "hub"
online-mode = true
motd = "§6My legacy network"
max-players = 100
proxy-protocol = false

[servers]
hub = "10.0.0.2:25565"
survival = "10.0.0.3:25565"
tekkit = "10.0.0.4:25565"
```

The [staff login](#staff-login) has a section of its own, `[staff]`:

| `chronus.toml` | Environment variable | Default | Meaning |
|---|---|---|---|
| `legacy-clients` | `CHRONUS_STAFF_LEGACY_CLIENTS` | `true` | staff on a 1.2.5 client must `/staff login` before they get their staff rights |
| `newer-clients` | `CHRONUS_STAFF_NEWER_CLIENTS` | `false` | staff on a 1.3 – 1.6.4 client must log in too. They are safe without it; turn it on to have one way of working for all staff |
| `session-minutes` | `CHRONUS_STAFF_SESSION_MINUTES` | `10` | minutes a login lasts (1 – 1440); `/staff logout` ends it earlier |
| `min-password-length` | `CHRONUS_STAFF_MIN_PASSWORD_LENGTH` | `5` | the shortest password `/staff register` accepts (1 – 64) |
| `disable-staff-warning` | `CHRONUS_STAFF_DISABLE_STAFF_WARNING` | `false` | `true` leaves out the warning at start-up that 1.2.5 sends the password unencrypted |

```toml
[staff]
legacy-clients = true
newer-clients = false
session-minutes = 10
min-password-length = 5
disable-staff-warning = false
```

A setting missing from an older `chronus.toml` takes its default; Chronus logs a warning and keeps running. A wrong setting (a typo such as `online-mode = flase`) stops Chronus: the last lines of its log (`docker logs chronus`) name the setting and what is wrong with it.

Chronus checks every server when it starts. A server that is down then is checked again every 15 seconds until it is up, so the start order of Chronus and the servers does not matter. DNS answers are cached for only 5 seconds, so a server that restarts with a new IP is found again quickly.

#### Advanced settings

Limits, timeouts and checks that most networks never need to change live in a second file, `chronus_advanced.toml`, next to `chronus.toml`. By default Chronus does not create or read it and uses its built-in defaults. Set `selfmanage_advanced_settings = true` in `chronus.toml` to manage them yourself: Chronus then creates the file, with a comment for every setting, if it is not there yet, and reads it at every start. Setting it back to `false` brings back the defaults and leaves the file as it is, so your values are kept for later.

| Section | What it sets | Defaults |
|---|---|---|
| `[login]` | how long a login may take, and how much a client may send before it is on a server | 30 s, 256 packets, 1 MiB |
| `[connections]` | open connections in total and per IP address, logins per IP per minute, and how long a client may stop taking data before it is closed | 1000, 10, 20, 60 s |
| `[mojang]` | Mojang checks at the same time, in total and per IP address, and how long to wait for Mojang | 32, 2, 10 s |
| `[usernames]` | which player names are refused: length, control characters, a blacklist and an optional whitelist of characters, each rule on or off | at most 16 characters; no control characters, no `space ; : / \ * ? " < > \|`, no names of only dots; whitelist off |
| `[commands]` | longest `/server` line, the wait between two typed `/server` or `/hub` commands, and the [guarded servers](#permissions) | 100 characters, 1 s, none |
| `[packets]` | largest packet from a server and from a client | 16 MiB, 1 MiB |
| `[legacy-clients]` | names that may not join with a 1.2.5 client (see [Authentication](#authentication)) | none |
| `[staff]` | wrong passwords in a row before `/staff login` is refused for a while, how long, and how long Chronus waits for a typed password | 5, 15 minutes, 60 s |
| `[proxy-protocol]` | the addresses a sorter may connect from, with `proxy-protocol = true` | any |
| `[shutdown]` | the kick message when Chronus stops, and how long it waits for players to go | "The server is restarting. Try again in a minute.", 3 s |

An unknown setting in the file is reported in the log and ignored; a missing one takes its default. A wrong value stops Chronus, and the log names the setting, as with `chronus.toml`.

### Preparing the servers

Do this on every server behind Chronus:

| Setting | File | Why |
|---|---|---|
| `online-mode=false` | `server.properties` | Chronus authenticates players itself; the server must trust Chronus. |
| `connection-throttle: -1` | `bukkit.yml` (CraftBukkit, Tekkit, MCPC+) | Behind a proxy every player comes from the proxy's address. CraftBukkit drops a second connection from one address within 4 seconds. See [Connection throttle](#connection-throttle). BungeeCord asks the same. |
| No public port | firewall or Docker network | A server in offline mode accepts any name. Only Chronus should be able to reach it. |
| `ChronusBridge.jar` | `plugins/` on Bukkit-based servers (Tekkit, MCPC+), `mods/` on Forge/FML servers without Bukkit; never both | Only on modded servers. See [ChronusBridge](#chronusbridge). |

> **Keep the servers private.** A server in offline mode accepts anyone with any name. Anything that can reach its port without going through Chronus can join as someone else: players from outside, but also other programs on the same machine and other containers on the same Docker network. Give the servers a network of their own with only Chronus on it, or firewall their ports so only Chronus's address gets in.

### Commands

Chronus handles these commands itself, for every player on every server. The servers never see them, so they work on vanilla servers too.

| Command | What it does |
|---|---|
| `/server` | lists the servers, and says which one you are on |
| `/server <name>` | moves you to that server |
| `/hub` | moves you to the default server (`default-server` in `chronus.toml`) |
| `/staff register` | sets your staff password (Chronus asks for it twice in chat) |
| `/staff login` | turns your staff rights on for `session-minutes` (Chronus asks for the password in chat) |
| `/staff logout` | turns them off again before the time is up |
| `/staff resetpass <player>` | clears a staff member's password, so they must `/staff register` again (needs `chronus.staff.reset`, see [Staff login](#staff-login)) |
| `/staff` | how long your login still lasts |

A player who asks for a server of another Minecraft version (other than 1.2.5, which every client can join) gets a message such as *"creative runs Minecraft 1.6.4; join with that version to play there."* and stays where they are. A server that kicks a player sends them back to the default server, with the reason in chat. Between two typed `/server <name>` or `/hub` commands a player waits a second (*"Wait a moment before switching again."*); portals and the way back after a kick do not wait.

#### Console

Chronus reads commands from its console (its standard input; in Docker see [With Docker Compose](#with-docker-compose)):

| Command | What it does |
|---|---|
| `staff resetpass <player>` | clears a staff member's password: they must `/staff register` again. The player's current or server name both work |
| `help` | lists the console commands |

Stop Chronus with Ctrl+C or by stopping its container or service. It then kicks every player with *"The server is restarting. Try again in a minute."* and waits up to 3 seconds for them to go, well within the 10 seconds `docker stop` allows.

### Permissions

Chronus has no permission system of its own: a proxy does not see a server's permission plugin (PermissionsEx, LuckPerms, …). The server the player is on can check one for it:

| Permission | Default | Gives |
|---|---|---|
| `chronus.server` | everyone | `/server` and `/server <name>`, for all servers |
| `chronus.staff` | operators | is staff: must `/staff login` before their other rights and op work (checked by [ChronusCore](#chronuscore)) |
| `chronus.staff.reset` | nobody | `/staff resetpass <player>` in game, after `/staff login` (checked by ChronusCore). Without it, only the Chronus console can reset passwords |

- **On a server with [ChronusPortals](#chronusportals):** Chronus asks the server first. A player without `chronus.server` gets *"You don't have permission to use /server."* To take it away, set `chronus.server` to false for a group in your permission plugin.
- **On a server without it** (vanilla, for example): every player can use `/server`.
- **Right after a join** ChronusPortals has not yet told Chronus that it checks permissions, so for that moment `/server` works for everyone. To close that gap, list the server under `guarded-servers` in the [advanced settings](#advanced-settings): Chronus then refuses `/server` there until ChronusPortals has answered (*"/server is not available here yet. Try again in a moment."*). Only list servers that have ChronusPortals; Chronus logs a warning for a listed server where it never answers.
- **`/hub` and portals** need no permission, so nobody gets stuck.

To limit where players can go, use the servers themselves, for example a whitelist (`white-list=true`). To give players other ways to switch, use [ChronusPortals](#chronusportals) or your own plugin with the [plugin messaging API](#plugin-messaging-api).

### Staff login

A 1.2.5 client cannot prove which server it joins (see [Authentication](#authentication)), so someone can take over a 1.2.5 account through another server. For a staff account that would mean staff rights in the wrong hands. With the staff login, a staff member has only the rights of a regular player until they type `/staff login` and their own password. Whoever takes over the account does not know the password, and is just a regular player.

**What you need:** [ChronusCore](#chronuscore) on every server where staff should log in, and on modded servers [ChronusBridge](#chronusbridge) 0.2.0 or newer (it takes the typed password out before the server sees it). Chronus asks for the password and keeps it; ChronusCore keeps the staff rights off on the server until Chronus says the player is logged in. A server without ChronusCore knows nothing of the login: staff have their rights there as before.

**How it goes for a staff member:**

1. On the first join as staff, Chronus says *"You are staff here: set your staff password with /staff register."*
2. `/staff register`: Chronus asks for a new password in chat, then for the same password again. The lines never reach a server, another player or a log. The password is kept as a salted hash (PBKDF2) in `staff.tsv`, next to `chronus.toml`.
3. `/staff login` and the password: the staff rights (and op, for an operator) are on for `session-minutes`, on every server of the network. `/staff logout` ends it earlier.
4. A command that needs the staff rights while they are off is refused, with *"That needs your staff rights: /staff login"*.

A forgotten password is cleared with `staff resetpass <player>` in the Chronus console, or in game by a logged-in staff member with `chronus.staff.reset` (on Forge servers without Bukkit there are no permissions: only the console). Who types a wrong password `max-attempts` times in a row (5) cannot try again for `lockout-minutes` (15); every wrong password is logged. A command typed instead of the password (starting with `/`) stops the prompt, and so does a switch to another server.

**Which clients:** by default only staff on a 1.2.5 client must log in (`legacy-clients = true`, `newer-clients = false` in `[staff]`, see [Configuration](#configuration)). 1.3 and newer clients are safe without it; turn `newer-clients` on to have one way of working for all staff.

**1.2.5 does not encrypt.** The password of a 1.2.5 player travels readable over the network between the player and Chronus, like everything else a 1.2.5 client sends. Nothing in Chronus can change that; Chronus says so in its log at every start (leave it out with `disable-staff-warning = true`). The login still does what it is for: someone who takes over a 1.2.5 staff account through another server has no staff rights.

### Player names

Every server keeps a player's inventory, homes, rank and so on under the player's name. When a player renames their account, a server would see a new player. Chronus therefore gives each account a **server name**: the name it first joined with. The servers always get that name, so nothing is lost; everyone sees the player's current name in chat, the player list and above their head (prefixes and colours stay).

- **Someone else takes the old name:** they get a server name of their own (`Steve_2`), so the two accounts never share data. They are shown by their own name.
- **From offline to online mode (or back):** in offline mode an account is known by its name only. When a network turns `online-mode` on, a player who logs in with a name that an offline entry has takes that entry over, once; their data stays theirs.

The names are kept in `players.tsv`, next to `chronus.toml` (one line per account: id, online or offline, server name, last name). `staff resetpass` accepts both names.

### Plugin messaging API

A plugin on any server can move a player, for portals, menus, NPCs and so on. It sends a plugin message on the channel **`Chronus`** with the text **`connect <server>`**:

```java
// in onEnable():
getServer().getMessenger().registerOutgoingPluginChannel(this, "Chronus");

// to move a player:
player.sendPluginMessage(this, "Chronus", "connect survival".getBytes("UTF-8"));
```

Chronus registers that channel for every player, so Bukkit lets plugins send on it. Chronus takes the message out; it never reaches the client. A player connected to the server directly, not through Chronus, does not listen on the channel: `player.getListeningPluginChannels().contains("Chronus")` tells you which case you have.

---

## Plugins

Chronus comes with three optional server-side jars, each in its own repository: [Chronus-Bridge](https://github.com/Petaki224/Chronus-Bridge), [Chronus-Core](https://github.com/Petaki224/Chronus-Core) and [Chronus-Portals](https://github.com/Petaki224/Chronus-Portals). All are built as Java 6 bytecode against the oldest API, so one jar runs on every server version from 1.2.5 to 1.6.4.

| Plugin | Server types | Needed when |
|---|---|---|
| [ChronusBridge](#chronusbridge) | CraftBukkit, Tekkit, MCPC+, Forge, FML (1.2.5 – 1.6.4) | the server runs mods |
| [ChronusCore](#chronuscore) | CraftBukkit, Tekkit, MCPC+, Forge, FML (1.2.5 – 1.6.4) | you want the [staff login](#staff-login) |
| [ChronusPortals](#chronusportals) | CraftBukkit and Bukkit-based servers (1.2.5 – 1.6.4) | you want portals to other servers |

### ChronusBridge

Source and downloads: [Petaki224/Chronus-Bridge](https://github.com/Petaki224/Chronus-Bridge).

Lets Chronus switch players to and from a **modded** server, with any mods.

To switch a player, Chronus has to know where each packet ends, and the pre-netty protocol does not say (there is no length prefix). For vanilla servers Chronus knows every packet layout. Mods add packets and change layouts, and Chronus cannot know those for every mod. ChronusBridge solves that from inside the server: it marks where each packet starts and ends, whatever the mod.

#### Dependencies

| | |
|---|---|
| Minecraft | 1.2.5 – 1.6.4 |
| Server types | CraftBukkit, Tekkit, MCPC+ (as a plugin); Forge, FML (as a mod) |
| Java | 8 or newer |
| Other plugins or mods | none |
| Clients | nothing: server-side only |

#### When you need it

- **Modded servers: yes.** Without it, a player on a modded server is kicked as soon as a mod sends a packet Chronus does not know, with: *"... This is a Forge server: install ChronusBridge on it (plugins/ or mods/)."*
- **Vanilla and CraftBukkit servers: no.** Plugins talk through plugin messages, which Chronus knows.

#### Setup

1. Put `ChronusBridge.jar` in the server's `plugins/` folder (CraftBukkit, Tekkit, MCPC+) **or** its `mods/` folder (Forge, FML). One jar for all of them.
2. Restart the server.
3. Chronus does not need a restart: it notices the bridge when the next player joins the server. Its log then says `Server <name>: Minecraft <version>, with ChronusBridge`.

There is nothing to configure.

**Versions:** the bridge and Chronus speak a link protocol with a version number. ChronusBridge 0.2.0 speaks version 2 (it also takes out `/staff` and the typed staff password); Chronus 0.2.0 understands versions 1 and 2, so an older bridge keeps working, only without the staff login on that server. Chronus 0.1.0 only knows version 1: with a new bridge it logs *"update the one that is older"*. Update Chronus first, then the bridges.

If a JVM refuses to let the bridge attach itself at runtime (rare: some hardened JVMs), start the server with the bridge as a Java agent instead:

```
java -javaagent:plugins/ChronusBridge.jar -jar server.jar nogui
```

#### Commands

None.

#### Permissions

None.

#### How it works

The bridge hooks the server's own packet read and write methods. It finds them by their shape, not by name, so it works with every mapping and every mod. Only connections that start with Chronus's greeting are affected; players who connect to the server directly, and server list pings, are left alone. On such a connection the bridge wraps each packet the server sends in a frame (`length, type, data`) and reports how many client bytes the server has read. Chronus then knows the packet boundaries in both directions without parsing a single modded packet, and switches the player at a boundary.

### ChronusCore

Source and downloads: [Petaki224/Chronus-Core](https://github.com/Petaki224/Chronus-Core).

The toolbox for a server behind Chronus. For now it does one thing: the server side of the [staff login](#staff-login). It keeps a staff member to the rights of a regular player, and takes their op, until Chronus says they are logged in. One jar for every server type: it is a Bukkit plugin and a Forge mod at the same time.

#### Dependencies

| | |
|---|---|
| Minecraft | 1.2.5 – 1.6.4 |
| Server types | CraftBukkit and Bukkit-based servers: Tekkit, MCPC+ (as a plugin); Forge and FML without Bukkit (as a mod) |
| Java | 6 or newer |
| Other plugins or mods | none. With PermissionsEx 1.19 it keeps the staff rights off in PermissionsEx too, see below |
| Chronus | 0.2.0 or newer; on a modded server ChronusBridge 0.2.0 or newer |
| Clients | nothing: server-side only |

**Tested (December 2026):** CraftBukkit 1.2.5 with PermissionsEx 1.19.2 and Essentials; Tekkit (1.2.5); Forge 1.2.5, 1.3.2, 1.4.7 and 1.6.4; the Hexxit modpack (1.5.2).

#### Setup

1. Put `ChronusCore.jar` in the server's `plugins/` folder (CraftBukkit, Tekkit, MCPC+) **or** its `mods/` folder (Forge, FML without Bukkit), never both, and restart the server. On a server with Bukkit and Forge (Tekkit, MCPC+) it goes in `plugins/`: in `mods/` there it does nothing, and says so in the log.
2. Say who is staff. With Bukkit: give staff the permission `chronus.staff` in your permission plugin; every operator is staff already. Forge without Bukkit has no permissions: staff are the operators (`/op <name>`).

There is nothing to configure. Who must log in, and for how long, is set in Chronus (`[staff]` in `chronus.toml`), for the whole network in one place.

#### Commands

None of its own: `/staff` is a command of Chronus, which takes it out before the server sees it. If `/staff` does reach the server, ChronusCore answers that the player did not come through Chronus 0.2.0 (or the server's ChronusBridge is older than 0.2.0).

#### Permissions

| Permission | Default | Meaning |
|---|---|---|
| `chronus.staff` | operators | staff: their other rights and op only work after `/staff login` |
| `chronus.staff.reset` | nobody | may `/staff resetpass <player>`, after `/staff login` |

These are Bukkit permissions. On Forge without Bukkit every operator is staff, and a forgotten password can only be reset in the Chronus console.

#### While the staff rights are off

- **A refused command:** the player gets the server's own answer, and below it *"That needs your staff rights: /staff login"*.
- **Permissions (Bukkit):** every check gets the answer for a regular player: with PermissionsEx, what its default group has; without it, Bukkit's defaults for a player who is not op. `chronus.staff` and `chronus.staff.reset` themselves are not affected.
- **PermissionsEx:** many plugins (Essentials, WorldEdit, WorldGuard) ask PermissionsEx directly instead of through Bukkit. ChronusCore keeps the staff rights off there as well (tested with PermissionsEx 1.19.2, also after `/pex reload`). Prefix, suffix and groups stay as they are, so chat looks the same. With a PermissionsEx version it does not know, ChronusCore logs an error at start: plugins that ask PermissionsEx directly then give staff their rights without a login.
- **Op:** many plugins and mods let an operator do anything without asking for a permission, so ChronusCore takes op away when an operator joins, and gives it back after `/staff login`. It keeps these operators in `held-ops.txt`: `plugins/ChronusCore/held-ops.txt` with Bukkit, `config/ChronusCore/held-ops.txt` on Forge. An operator who leaves, or a server that stops, has no op in `ops.txt` while away. `/deop <name>` takes someone out of the list for good; `/op <name>` on a staff member whose rights are off counts from their next login.
- **Until Chronus says anything** (for example a player who connects to the server directly, not through Chronus), the staff rights stay off. After 15 seconds without word from Chronus, ChronusCore says so in the log.

If you remove ChronusCore, give the players in `held-ops.txt` op again with `/op`.

### ChronusPortals

Source and downloads: [Petaki224/Chronus-Portals](https://github.com/Petaki224/Chronus-Portals).

Portals to other servers of the Chronus network, like AdvancedPortals on a Velocity network: a box of water that sends whoever walks in to a server.

#### Dependencies

| | |
|---|---|
| Minecraft | 1.2.5 – 1.6.4 (tested on CraftBukkit 1.2.5, 1.4.7 and 1.6.4) |
| Server types | CraftBukkit and Bukkit-based servers (Tekkit, MCPC+) |
| Java | 6 or newer |
| Required | the server must be behind **Chronus**: the portals send players through it |
| Optional | **WorldEdit** (tested with 5.3), to select a portal's box instead of typing its corners |

#### Setup

1. Put `ChronusPortals.jar` in `plugins/` of the server with the portals (usually the hub). Add WorldEdit too if you want to select boxes with it.
2. Restart the server. The plugin writes `plugins/ChronusPortals/config.yml`.
3. Build a frame for the portal (any blocks).
4. Select the inside of the frame with WorldEdit: `//wand` and click two opposite corners, or `//pos1` and `//pos2`.
5. Run `/cportal create <name> <server>`. `<server>` is a name from `[servers]` in `chronus.toml`.
6. Fill the box with water, for example with `//set water`. The water does not flow out of it.

Without WorldEdit, or from the console, give the world and two opposite corners:

```
/cportal create survival survival world -5 64 -29 5 73 -29
```

#### Commands

| Command | What it does | Permission |
|---|---|---|
| `/cportal create <name> <server>` | makes a portal from your WorldEdit selection (players only) | `chronusportals.admin` |
| `/cportal create <name> <server> <world> <x1> <y1> <z1> <x2> <y2> <z2>` | makes a portal from two corners (players and console) | `chronusportals.admin` |
| `/cportal remove <name>` | removes a portal (the blocks stay) | `chronusportals.admin` |
| `/cportal list` | lists the portals, their servers and their boxes | `chronusportals.admin` |

`create` with a name that already exists replaces that portal.

#### Permissions

| Permission | Default | Gives |
|---|---|---|
| `chronusportals.admin` | ops | every `/cportal` command |
| `chronus.server` | everyone | Chronus's `/server` and `/server <name>` on this server (see [Chronus permissions](#permissions)) |

Going through a portal needs no permission: every player can. With a permission plugin, give `chronusportals.admin` to the groups that may build portals (groups with `*` already have it).

#### Going through a portal

- A player who steps into water inside a portal's box is sent to its server.
- A player who arrives inside a portal (back from that server, where they left) is not sent again until they step out of it.
- If Chronus refuses the switch (the server runs another Minecraft version, or it is down), the player gets the reason in chat and is pushed back out of the portal after a second.
- A player connected to the server directly, not through Chronus, gets *"This portal only works through the Chronus proxy."*

#### Configuration

`plugins/ChronusPortals/config.yml`:

| Setting | Default | Meaning |
|---|---|---|
| `trigger-blocks` | `[WATER, STATIONARY_WATER]` | the blocks inside the box that send a player (Bukkit material names) |
| `stop-flow` | `true` | water and lava inside a portal do not flow out of it |
| `throwback` | `0.7` | how hard a player the switch failed for is pushed back out; `0` = not at all |
| `spawn-on-join` | `false` | every player who joins (also back from another server) lands on the spawn of the main world, not where they left. Like EssentialsX's spawn-on-join on a modern hub. Off: Bukkit's own behaviour, the spot where they left (often inside the portal) |
| `always-day` | `false` | it is always day (noon) in this server's normal worlds: the clock is set back every 5 seconds, since Minecraft before 1.6 has no `doDaylightCycle`. Handy on a hub |

The portals themselves are kept in `plugins/ChronusPortals/portals.yml`, written by `/cportal`:

```yaml
survival:
  server: survival
  world: world
  min: -5,64,-29
  max: 5,73,-29
```

---

## Behind a sorter

Pre-netty (1.2.5 – 1.6.4) and netty (1.7.2+) clients can share one public port. A sorter in front looks at the first byte of each connection and passes the connection on untouched:

| First byte | Client | Goes to |
|---|---|---|
| `0x02` (handshake) or `0xFE` (server list ping) | 1.2.5 – 1.6.4 | Chronus |
| anything else (a VarInt packet length) | 1.7.2+ | a modern proxy such as Velocity |

A netty packet length can never be `0x02`. It can start with `0xFE` (a length of 254 is `0xFE 0x01`, followed by the handshake id `0x00`), while a legacy ping is `0xFE` alone, `0xFE 0x01` alone or `0xFE 0x01 0xFA`, so the sorter tells those apart by the third byte.

An HAProxy configuration that does this:

```
frontend minecraft
    mode tcp
    bind :25565
    tcp-request inspect-delay 5s
    tcp-request content accept if { req.len gt 0 }
    acl legacy_handshake req.payload(0,1) -m bin 02
    acl legacy_ping      req.payload(0,1) -m bin FE
    acl netty_length_254 req.payload(1,2) -m bin 0100
    use_backend chronus if legacy_handshake
    use_backend chronus if legacy_ping !netty_length_254
    default_backend velocity

backend chronus
    mode tcp
    server chronus chronus:25565 send-proxy-v2

backend velocity
    mode tcp
    server velocity velocity:25577 send-proxy-v2
```

`send-proxy-v2` puts a PROXY protocol header in front of each connection, so the proxies see the player's address instead of the sorter's. Turn on `proxy-protocol` in Chronus (and `haproxy-protocol` in Velocity) to read it, and publish only the sorter's port. To make sure nobody else can send such a header, list the sorter under `trusted-sorters` in the [advanced settings](#advanced-settings), for example `["haproxy"]`: Chronus then refuses connections from any other address.

---

## How it works

### Why

Modern proxies such as Velocity and BungeeCord, and translation tools such as ViaVersion, start at Minecraft 1.7. That is where Mojang switched to the "netty" network protocol. Clients from before 1.7 speak an older protocol that changes with almost every release, and nothing translates between those versions.

Without a translator, every legacy version would need its own server. Chronus fixes that:

```
  1.2.5 client ─────┐                 ┌──►  hub (1.2.5)          every client, translated
  1.3.x client ─────┤                 ├──►  survival (1.2.5)     every client, translated
  1.4.x client ─────┼──►  Chronus  ───┼──►  tekkit (1.2.5 Forge) 1.2.5 Forge clients
  1.5.x client ─────┤                 ├──►  hexxit (1.5.2 FML)   1.5.2 FML clients
  1.6.4 client ─────┘                 └──►  creative (1.6.4)     1.6.4 clients
```

A client can play on a server of its own version, and on every 1.2.5 server: Chronus translates newer clients down to 1.2.5. A 1.2.5 hub therefore lets every player in. It runs the **oldest** supported version on purpose. Newer clients already know every block and item that exists in 1.2.5, so translating "upward" only means rewriting packet formats, not replacing content the client has never seen. ViaVersion works in the same direction: old server, new client.

### The pre-netty protocol

Before 1.7, a packet is one **id byte** followed by its fields. There is **no length prefix**. To know where a packet ends you must know its exact layout, and that layout depends on the protocol version. Strings are a 16-bit length followed by UTF-16BE characters.

Each release has its own protocol number:

| Protocol | Minecraft |
|---|---|
| 29 | 1.2.4 – 1.2.5 |
| 39 | 1.3.1 – 1.3.2 |
| 47 | 1.4.2 |
| 49 | 1.4.4 – 1.4.5 |
| 51 | 1.4.6 – 1.4.7 |
| 60 | 1.5 – 1.5.1 |
| 61 | 1.5.2 |
| 73 | 1.6.1 |
| 74 | 1.6.2 |
| 78 | 1.6.4 |

### Telling clients apart

Chronus reads only the **first packet** of a connection and decides what to do with it:

| First packet | What Chronus does |
|---|---|
| Server list ping (`0xFE`) | answers it itself, in the format of the client's version (see [Server list](#server-list)) |
| 1.2.5 handshake (`0x02`, string `"username;host:port"`) | authenticates the player with Mojang, then connects them to the hub |
| 1.3+ handshake (`0x02`, protocol byte, username, host, port) | runs the encrypted login, authenticates the player, then connects them to the hub and translates |
| Unsupported version (e.g. 1.2.3, or a 1.6.3 pre-release) | kicks the player: *"Minecraft with protocol 77 is not supported. Use 1.2.5 - 1.6.4."* |
| Anything else | closes the connection |
| Default server unreachable | kicks the player: *"hub is offline. Try again later."* |

Both handshakes start with `0x02`. The byte after it tells them apart. In 1.2.5 it is the high byte of the string length, which is always `0` for a handshake of at most 255 characters. In 1.3 and newer it is the protocol number, which is 39 or higher.

Once a player is authenticated, Chronus connects them to the default server and relays **packet by packet** in both directions. Reads are paced by writes (back-pressure), so a slow connection never fills up memory.

### Server list

Chronus answers server list pings itself, with the `motd` and `max-players` from `chronus.toml` and the number of players connected through it. Each generation of clients pings differently and expects its own answer format:

| Client | Ping | Answer |
|---|---|---|
| 1.2.5 – 1.3 | `0xFE` | `motd§online§max` (colour codes left out: these clients split on `§`) |
| 1.4 – 1.5 | `0xFE 0x01` | `§1`, protocol, version, motd, online, max |
| 1.6 | `0xFE 0x01` + `0xFA "MC\|PingHost"` with the client's protocol | the same |

A 1.4+ client shows the server as compatible (signal bars, Join button enabled) when the answered protocol matches its own, and otherwise shows the version text in red with the Join button disabled. A 1.6 client says its protocol, so it gets its own number back. A 1.4 or 1.5 client does not: all of them ping with the same bytes. Chronus answers them with an empty protocol field; the client parses that field with its own protocol number as fallback (checked in the official 1.4.2 - 1.5.2 clients), so every 1.4 and 1.5 version shows the server as compatible.

### Packet framing

Because there is no length prefix, Chronus walks over every packet's fields to find where it ends. That is what the `PacketFramer` does, using a **protocol definition**: per version and direction, every packet id with its field layout. A complete packet is passed on as one unit; an incomplete one waits for more bytes. Translation builds on this, since a step has to see whole packets to change them.

The 1.2.5 definition (`Protocol1_2_5`, 70 packets) was taken from the 1.2.5 server code, not from memory or a wiki: the read method of each packet class, disassembled from CraftBukkit 1.2.5, which has readable class names. Two layouts depend on data rather than on the packet:

- **Item slots** carry NBT only for items with durability (tools, weapons, armour, bow, fishing rod, flint and steel, shears). The list of those 49 item ids comes from the 1.2.5 item table. For an item id 1.2.5 does not know (a mod's item), Chronus looks ahead: NBT is either "none" (`-1`) or a length followed by gzip data, which always starts with `1F 8B`.
- **Entity metadata** is a list of typed entries, ended by the byte `0x7F`.

If Chronus meets an unknown packet id or a packet that cannot be valid, it can no longer follow the stream. It kicks the player with the packet id and the packet before it, and logs the same. A wrong layout usually shows up as a garbage id right after the faulty packet, so the previous packet is the first suspect.

### Translation

A client newer than the hub is translated **one protocol step at a time**, the way ViaVersion does it (Chronus has its own code; ViaLegacy was only read as a reference):

```
  client 1.6.4 ⇄ 1.6 step ⇄ 1.5 step ⇄ 1.4.6 step ⇄ 1.4.4 step ⇄ 1.4.2 step ⇄ 1.3 step ⇄ hub 1.2.5
```

Each step (`protocol/v1_x/Translation1_x`) knows only what changed between its version and the one before it, and rewrites only those packets; all others pass unchanged. Steps keep a little state per player where needed (which entities exist, where the note blocks are). The protocol definition of every version (`Protocol1_x`) is built on the previous one and lists only the packets that changed.

**Source:** the packet layouts were read from the server code of each version (CraftBukkit 1.3.1, 1.4.2, 1.4.5, 1.4.7, 1.5.0, 1.5.2, 1.6.2 and 1.6.4, disassembled and compared version by version), as were the entity metadata layouts. Every definition was then checked against the official vanilla server of that version: a test client read 5,000–44,000 packets from each without a framing error.

The main changes per step:

| Step | What changes |
|---|---|
| 1.3 | encrypted login; item slots always carry NBT; chunk unload is a `0x33` without sections; entity destroy takes a list; block ids in block changes become shorts; block actions (note blocks, pistons, chests) carry the block id, which Chronus takes from the chunk data it has seen; abilities become bit flags; mob spawners send NBT; client status (`0xCD`) replaces the respawn request |
| 1.4.2 | time packet adds the world age; dropped items use slots; world events add a flag |
| 1.4.4 | map data length becomes a short |
| 1.4.6 | dropped items become objects (type 2) plus metadata; objects add yaw and pitch |
| 1.5 | minecarts become one object type; windows add "literal title"; inventory clicks get modes (see below) |
| 1.6 | chat from the server is JSON; health is a float; living-entity metadata moved (wrong types crash the client, so Chronus tracks each entity's kind and rewrites its metadata); abilities use float speeds |

**Inventory clicks from 1.5 on:** 1.5 added click modes that 1.2.5 does not know (number keys, middle click, drop with Q, dragging, double click). Chronus sends such a click with a button the 1.2.5 server ignores and an item that cannot match. The server then rejects it and sends the real inventory, so the client is back in sync instead of showing items that are not there.

### Item allowlist

A newer client can hold items 1.2.5 has never heard of, for example emeralds or ender chests from its creative inventory. A 1.2.5 server that reads such an item fails on it (it looks the id up in its item list, gets null and drops the player). Chronus therefore lets only the item ids 1.2.5 knows through to the hub (`protocol/v1_2_5/KnownItems`, taken from the registries of the official 1.2.5 server jar):

| Ids | What |
|---|---|
| 1 – 124 | blocks (stone … redstone lamp) |
| 256 – 385 | items (iron shovel … fire charge) |
| 2256 – 2266 | music discs |

The filter (`network/ItemFilter`) runs on every client's packets after translation, so it sees the 1.2.5 layout whatever the version. Three packets carry an item:

- **Place (`0x0F`) and window click (`0x66`):** the item is only the client's idea of what it holds; the server works from its own inventory. An unknown item is sent as "no item". For a click the server then sees a mismatch, rejects it and sends the real inventory.
- **Creative slot (`0x6B`):** the slot is emptied on the hub, and the hub is asked to send the real inventory (the same rejected-click mechanism as above), so the item disappears from the client's screen too.

### Creative inventory

From 1.3 on, the creative screen shows the whole inventory and the armour slots, and the client sends every change there as a creative-slot packet (`0x6B`). A 1.2.5 server only accepts those for the hotbar (slots 36 – 44): a 1.2.5 creative player had no inventory screen. Without help, an item put anywhere else is gone after the next inventory update.

Normal window clicks (`0x66`) do reach every slot, also in creative. So `network/CreativeInventory` carries out a creative change to slot T as a short series the hub accepts, with a hotbar slot H as a stepping stone:

1. creative: H := the new item (or empty, to clear T)
2. click H: the item goes onto the cursor
3. click T: the cursor goes into T, what T held goes onto the cursor
4. click H: the cursor goes into H
5. creative: H := what H held before

The hub accepts a click only if the packet names exactly what the slot held before (id, count, damage and NBT), and after a mismatch it refuses all clicks until the client answers. So Chronus keeps a copy of the player's inventory as the hub sent it, and keeps the hub's confirmations of its own clicks away from the client. This runs only for translated clients (1.3+), and only in creative with no other window open.

### Authentication

Chronus authenticates players itself, the way Velocity and BungeeCord do. Backends run in **offline mode** and trust Chronus. This matters for two reasons:

- **Several servers:** a player authenticates once, at the proxy. Moving between servers later needs no new authentication.
- **Encryption (1.3+):** the client encrypts with the key of whoever authenticates it. Chronus has to read the packets to translate them, so Chronus must hold that key.

Legacy clients announce a join with `joinserver.jsp`, which Mojang still runs for every version from 1.2.5 to 1.6.4. Chronus checks it with `hasJoined`, the check of modern servers, which sees those joins too and answers with the account's profile. For a 1.2.5 client it works like this:

```
  client                     Chronus                          Mojang
    | -- handshake --------->  |                                  |
    | <-- handshake reply ---  |  (fresh random server id)        |
    | ---------------- joinserver.jsp (name, session, id) ------> |
    | -- login request ----->  |                                  |
    |                          | -- hasJoined (name, id) -------> |
    |                          | <------- profile (account id) -- |
    |   profile: connect to the hub  /  none: kick                |
```

Only the real account owner can complete the `joinserver.jsp` step, because it needs the account's session token. Someone who joins with a name that isn't theirs is kicked with *"Failed to verify username!"* and never reaches a backend.

Mojang's answer also gives the account's id, which Chronus uses to give the player the same name on the servers every time (see [Player names](#player-names)). Chronus then replays the player's handshake and login request to the backend. The backend's own handshake reply is dropped, because the client has already seen Chronus's reply.

**A weakness of the 1.2.5 login:** the server id is the only thing that ties a player's `joinserver.jsp` to one server, and the client accepts any id. The owner of another 1.2.5 server that a player joins can hand that player Chronus's id and log in to Chronus with the player's name while the check is still valid. Vanilla 1.2.5 servers had the same weakness; 1.3 and newer clients are not affected, because their check covers Chronus's own key. Against this, the [staff login](#staff-login) keeps a taken-over staff account without staff rights. Or list staff names under `[legacy-clients] blocked-names` in the [advanced settings](#advanced-settings): those names can then only join with 1.3 or newer.

**Tested (December 2026):** a 1.2.5 client started from the current Minecraft launcher with a Microsoft account is authenticated by Chronus with `hasJoined` and joins an offline-mode 1.2.5 hub. A 1.6.4 client with the same account joins the same way, and both get the same account id.

The server id must be a **signed** hexadecimal `long`, the way vanilla makes it (`Long.toString(random, 16)`, e.g. `-4a82fb886859060e`). The 1.2.5 client parses it as a `long` and refuses anything else with *"The server responded with an invalid server key"*.

From 1.3 on the login is encrypted, so Chronus is the end point of it (`EncryptedLoginHandler`):

```
  client                                   Chronus                        Mojang
    | -- 0x02 handshake (protocol, name) --> |                               |
    | <-- 0xFD server id, public key, token  |                               |
    | ------------ joinserver.jsp (name, session, hash) ------------------> |
    | -- 0xFC secret + token (RSA) --------> |                               |
    | <-- 0xFC (empty) ---------------------- |   from here on: AES/CFB8     |
    | -- 0xCD "ready to spawn" ------------> |                               |
    |                                         | -- hasJoined (name, hash) -------> |
    |                                         | <--------- profile (account id) - |
    |       verified: log in to the hub as a 1.2.5 player and translate      |
```

The hash is SHA-1 over the server id, the shared secret and the public key, written as a signed hex number. The hub then gets a normal 1.2.5 handshake and login request from Chronus. In offline mode the server id is `-`: the client skips Mojang, but the connection is still encrypted, as it was with vanilla servers.

### What each server runs

The config names the servers and their addresses, nothing more. Chronus finds out what each one runs when it starts (and again after a join to a server fails, or when a server it found without the bridge sends a Forge handshake: the bridge may have been installed since, or not yet loaded when Chronus checked), with a few short connections: a server list ping gives the protocol of a 1.4+ server; a 1.2.5 handshake tells 1.2.5 from 1.3; a greeting tells whether the server has [ChronusBridge](#chronusbridge). It logs what it found:

```
Server hub: Minecraft 1.2.5, with ChronusBridge
Server creative: Minecraft 1.6.4, no ChronusBridge
```

### Switching

A switch works like Velocity's: Chronus logs the player in to the new server in the background, then swaps the client over to it with a respawn, so the client loads the new world without disconnecting. Packets the new server sends before the old one is fully drained are held back and delivered in order once the swap is done.

### Connection throttle

CraftBukkit drops, without a word, a connection that comes within 4 seconds of the one before from the same address (`connection-throttle` in `bukkit.yml`). Behind a proxy every player comes from the proxy's address, so two players joining one server within 4 seconds hit it. Chronus notices a connection the server dropped right away, tries again after the throttle, and logs once per server:

```
Server survival dropped a connection that came right after another one: its connection throttle. Chronus waits and tries again; for no wait, set connection-throttle: -1 in its bukkit.yml.
```

Set `connection-throttle: -1` on every CraftBukkit server behind Chronus, so nobody waits.

---

## Building from source

Chronus needs Java 21 and Maven:

```
mvn package        # gives target/chronus.jar
java -jar target/chronus.jar
```

Or with Docker: `docker build -t chronus .` (see the `Dockerfile`).

The plugins are built in their own repositories: see [ChronusBridge](https://github.com/Petaki224/Chronus-Bridge#building-from-source), [ChronusCore](https://github.com/Petaki224/Chronus-Core#building-from-source) and [ChronusPortals](https://github.com/Petaki224/Chronus-Portals#building-from-source).

## Project layout

```
src/main/java/chronus/
  Chronus.java              entry point
  config/ChronusConfig      settings from chronus.toml and environment variables
  config/AdvancedSettings   settings from chronus_advanced.toml, or the defaults
  config/UsernameRules      which player names are refused
  config/AddressRange       an IP address, range or host name (trusted sorters)
  network/ChronusServer     accepts connections, gives each one an InitialHandler
  network/ProxyProtocolHandler  takes the player's address from a sorter's PROXY protocol header
  network/ClientAddress     the player's address: from that header, or the socket's
  auth/Authenticator        interface: server id + "did this player join?"
  auth/MojangAuthenticator  asks Mojang whether the player announced the join (hasJoined), and their account id
  auth/OfflineAuthenticator accepts everyone (local testing only)
  network/InitialHandler    reads the first packet and decides what happens
  network/LoginHandler      authenticates a 1.2.5 player before any backend sees them
  network/EncryptedLoginHandler  login of 1.3 - 1.6.4 players: RSA key exchange, AES, authentication
  network/Encryption        AES/CFB8 stream encryption handlers
  network/OnlinePlayers     the connected players: for the server list and the kick on shutdown
  network/ConnectionLimits  connections and logins per IP address, Mojang checks at the same time
  network/StallWatch        closes a connection that stopped taking data
  network/LogText           escapes control characters in text from the network before it is logged
  network/PlayerSession     one player: their servers, switching, /server, /hub and /staff
  network/NameDisplay       shows players by their current name where the servers use their server name
  network/Staff, StaffLogin  the staff login: who is logged in, the password prompt, lockouts
  network/Console           console commands (staff resetpass)
  network/Services          what the players share: their names and the staff login
  players/PlayerNames       the server name of each account (players.tsv)
  staff/StaffPasswords      the staff passwords, as PBKDF2 hashes (staff.tsv)
  network/ClientConnection  the client's packets (or bytes) to the server they are on
  network/ServerConnection  one connection to a server, with its pipeline
  network/BackendProbe      finds out which version each server runs and whether it has the bridge
  network/BackendConnector  opens a connection to a server
  network/BackendHandshakeHandler  logs an authenticated player in to a server, as a client of its version
  network/JoinData          what the client sent at login, to replay to each server
  network/ConnectionThrottle  tries again when a server's connection throttle dropped a connection
  network/BridgeLink, BridgeDecoder  the link to ChronusBridge: frames and reports from the server
  network/PacketFramer      cuts the byte stream into whole packets (per direction)
  network/TranslationHandler  runs packets through a player's chain of translation steps
  network/ItemFilter        keeps item ids 1.2.5 does not know away from the hub
  network/CreativeInventory  creative items outside the hotbar for 1.3+ clients, as clicks the hub accepts
  network/RelayHandler      copies bytes or packets from one connection to the other
  protocol/ProtocolVersion  every supported version: protocol number, layout, translation step
  protocol/ServerListPing   server list answers in the old and the new format
  protocol/codec/           protocol definitions: Direction, FieldType, Fields, PacketDefinition, ProtocolDefinition
  protocol/translation/     TranslationStep (interface) and Packets (rewrite helpers)
  protocol/v1_2_5/Protocol1_2_5  every 1.2.5 packet layout (protocol 29)
  protocol/v1_2_5/KnownItems     the item ids 1.2.5 knows (for the item allowlist)
  protocol/v1_3/            1.3 layout, translation 1.3 <-> 1.2.5, ActionBlocks (block ids for block actions)
  protocol/v1_4_2/ v1_4_4/ v1_4_6/ v1_5/ v1_6/   layout and translation step of each later version
  protocol/PacketIds        packet ids Chronus recognises
  protocol/LegacyStrings    pre-netty strings (16-bit length + UTF-16BE)
  protocol/Handshake        the 1.2.5 handshake "username;host:port" and the server's reply
  protocol/LoginRequest     the 1.2.5 login request (protocol version + username)
  protocol/Disconnect       kick packet to the client
src/main/resources/
  chronus.toml              the default config, written on first start
  chronus_advanced.toml     the advanced settings, written when selfmanage_advanced_settings = true
```

## Roadmap

| Phase | Content | Status |
|---|---|---|
| 1 | Core: connection handling, relay 1.2.5 → 1.2.5, container | done |
| 2 | Authentication in Chronus; config file (`chronus.toml`) | done |
| 3 | Packet framing: full 1.2.5 protocol definition | done |
| 4 | Version detection for all legacy clients; server list ping per version | done |
| 5 | Translation 1.3 → 1.2.5, including encryption (the biggest step) | done |
| 6 | Translation 1.4, 1.5 and 1.6 | done |
| 7 | Running behind a protocol sorter (HAProxy) next to a modern proxy | done |
| 8 | A network: several servers of any version, vanilla or modded, `/server` switching, ChronusBridge | done, tested with test clients |
| 9 | ChronusPortals: portals to other servers | done |
| 10 | IP forwarding: servers see the player's real IP address | planned |
| 11 | Extensive testing with real modded clients | planned |
| 12 | Fallback: when a server goes down, its players go to the hub instead of being kicked | planned |
| 13 | `/chronus reload`: reload `chronus.toml` without a restart | planned |
| 14 | Forced hosts: a hostname (for example `tekkit.example.com`) sends players straight to a server | planned |
| 15 | `/glist`: who is on which server, across the network | planned |

Next to the phases: the [item allowlist](#item-allowlist) and the [creative inventory](#creative-inventory) (both done).

**Tested (December 2026):** real clients of 1.2.5, 1.3.1, 1.3.2, 1.4.2, 1.4.4, 1.4.5, 1.4.6, 1.4.7, 1.5.1, 1.5.2, 1.6.1, 1.6.2 and 1.6.4 joined the hub through Chronus in online mode.

## Known limitations

- **No IP forwarding (yet):** the servers see every player with Chronus's IP address. I am still looking into how I want to design this part (see the [roadmap](#roadmap)).
- **Versions:** a client plays on servers of its own version and on 1.2.5 servers (translated). A 1.6.4 client cannot join a 1.4.7 server, for example: that would need translation upward, to content the server does not know. A modded server still needs the matching modded client.
- **Permissions:** `chronus.server` is only checked on servers with ChronusPortals; elsewhere every player can use `/server` (see [Permissions](#permissions)).
- **1.2.5 logins:** the 1.2.5 login cannot tell Mojang which server a player joins, so another 1.2.5 server's owner can pass as that player (see [Authentication](#authentication)). The [staff login](#staff-login) keeps staff rights out of reach; the account itself can still be used.
- **Staff passwords on 1.2.5:** 1.2.5 does not encrypt, so a 1.2.5 player's staff password can be read on the network between the player and Chronus.
- **Sounds on 1.3+ clients:** from 1.3 on, many sounds (mobs, for example) are sent by the server. A 1.2.5 server does not send them, so newer clients hear fewer sounds.
- **Newer inventory actions (1.5+):** number keys, dragging, double click and dropping with Q in the inventory are undone (see above).
- **Fishing rods on 1.3+ clients:** 1.2.5 does not say who cast a fishing bobber, so newer clients do not show it.
- **Newer features:** horses, leads, scoreboards, tab completion and so on do not exist on a 1.2.5 hub.

## License

Copyright (C) 2026 Evius. Licensed under the GNU General Public License v3.0, see [LICENSE](LICENSE). The translation code is my own; ViaLegacy (GPL-3) was only read as a reference, and no code was copied from it.
