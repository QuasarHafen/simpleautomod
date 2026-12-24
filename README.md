# SimpleAutoMod

[![Modrinth](https://img.shields.io/badge/Modrinth-simpleautomod-00AF5C?logo=modrinth)](https://modrinth.com/mod/simpleautomod)
[![CurseForge](https://img.shields.io/badge/CurseForge-simpleautomod-F16436?logo=curseforge)](https://www.curseforge.com/minecraft/mc-mods/simpleautomod)
[![GitHub Release](https://img.shields.io/github/v/release/QuasarHafen/simpleautomod)](https://github.com/QuasarHafen/simpleautomod/releases)
![Minecraft](https://img.shields.io/badge/Minecraft-26.3-62B47A)
![Loader](https://img.shields.io/badge/Loader-Fabric-DBD0B4)
![Side](https://img.shields.io/badge/Side-Server-blue)

Rein **serverseitige** Auto-Moderation für Fabric. Nimmt Admins die Routinearbeit ab:
filtert den Chat, erkennt X-Ray- und Grief-Verdacht, vergibt Strafpunkte und eskaliert
automatisch bis ins Jail ([SimpleJail](https://github.com/QuasarHafen/simplejail)).
Spieler brauchen **keine** Mod auf dem Client.

> [!NOTE]
> **Downloads gibt es auch auf [Modrinth](https://modrinth.com/mod/simpleautomod) und
> [CurseForge](https://www.curseforge.com/minecraft/mc-mods/simplewarden).**
> Alle drei Seiten bekommen bei jedem Release dieselbe Jar. Wer Updates automatisch
> über einen Launcher oder AutoModpack bezieht, nimmt am besten Modrinth.

## Funktionen

### Chat-Filter

- Verbotene Wörter (mit Leetspeak-Erkennung: `1d10t`, `iiidiooot` …), eigene Regex-Muster
- Spam: zu viele Nachrichten in kurzer Zeit, dieselbe Nachricht immer wieder
- Caps-Lock, Werbung (Server-IPs, fremde Domains; Whitelist für YouTube, Modrinth …)
- Mute mit Dauer, gilt auch für `/me` und `/say`

### Anti-X-Ray

- Zählt gefundene **Adern** (nicht Blöcke) pro Zeitfenster, z. B. mehr als 6 Diamant-Adern in 20 min
- Meldung enthält, wie viel Stein dabei abgebaut wurde (wenig Stein + viele Adern = verdächtig)
- Standardmäßig nur Meldung, keine Strafpunkte

### Grief-Erkennung

- Merkt sich, wer welchen Block gesetzt hat (kompakt, `config/simpleautomod-blocks.dat`)
- Wer viele fremde Blöcke abbaut oder viele fremde Kisten öffnet, wird gemeldet
- Besitzer bekommen eine Sammelmeldung, wenn jemand ihre Blöcke abbaut
- `/automod trust <spieler>`: Freunde/Mitbewohner werden nicht gemeldet
- Felder, Fackeln usw. zählen nicht (einstellbar)

- **Lava, Feuer und TNT** an fremden Bauten werden gemeldet
- `/automod trusts [spieler]`: Admins sehen, wer wem vertraut

### Server-Helfer

- **`/report <spieler> <grund>`** für alle Spieler, landet ingame, im Log und auf Discord (mit Cooldown)
- **Neue Spieler:** Meldung beim ersten Join und eine Begrüßung mit den wichtigsten Regeln
- **PvP- und Haustier-Kills:** Meldung, wenn jemand einen Spieler oder ein fremdes gezähmtes Tier tötet.
  Der Besitzer wird benachrichtigt, für Haustier-Kills gibt es standardmäßig 2 Strafpunkte
- **Admin-Notizen** pro Spieler (`/automod note`), erscheinen auch bei `/automod strikes`
- **Ankündigungen:** Regel-Hinweise alle 20 Minuten im Chat (Texte einstellbar)

### Auto-Reconnect-Erkennung (NoRisk Client)

Der NoRisk Client verbindet sich nach einem Abbruch automatisch neu: nach **5 s**, bei erneutem
Fehlschlag nach **10 s**, **15 s**, **30 s** und danach alle **60 s**. Wer z. B. wegen AFK-Timeout
gekickt wird, ist also nach rund 5 s wieder da. SimpleAutoMod erkennt diese Abstände:

- **wahrscheinlich:** Login rund 5 s nach dem Verbindungsende
- **sicher:** mehrere Stufen in Folge (5 → 10 → 15 …)

Meldung ingame, im Log und auf Discord, mit Abstand und (falls bekannt) AFK-Kick davor.
Optional (`reconnect.blockSeconds`) wird ein erkannter Auto-Reconnect direkt wieder getrennt,
standardmäßig nur nach einem AFK-Kick. AFK-Bots kommen in `reconnect.exemptPlayers`.

Es gibt zwei Teile:

- **Survival (Fabric-Mod):** sieht Reconnects bis auf den Server und erkennt AFK-Kicks
  (über `player-idle-timeout` in `server.properties`)
- **Velocity-Plugin** `simpleautomod-velocity-<version>.jar`: sieht auch Versuche, die nie beim
  Survival ankommen (z. B. während eines Neustarts), und den genauen Kick-Grund. Config in
  `plugins/simpleautomod-velocity/config.json`, Log in `automod.log` daneben,
  `/automodproxy` lädt neu (Permission `simpleautomod.admin`), Meldungen an Spieler mit
  `simpleautomod.alerts` oder in `alertPlayers`

**Strafpunkte und Eskalation** (Standard)

| Punkte | Folge |
| --- | --- |
| 2 | Verwarnung |
| 4 | Mute 10 min |
| 6 | Mute 1 h |
| 8 | Jail 1 h (SimpleJail) |
| 12 | Jail 1 Tag |

Punkte verfallen nach 7 Tagen. Ist ein Spieler offline, wird die Strafe beim nächsten Login ausgeführt.

**Meldungen** ingame an OPs, in `logs/automod.log` und optional an einen Discord-Webhook.

## Befehle

| Befehl | Wer | Wirkung |
| --- | --- | --- |
| `/automod` | OP | Übersicht (Status, Mutes, Strafpunkte) |
| `/automod reload` | OP | Config neu laden |
| `/automod strikes <spieler>` | OP | Strafpunkte mit Gründen |
| `/automod strike <spieler> <punkte> <grund>` | OP | Punkte von Hand vergeben |
| `/automod pardon <spieler>` | OP | Punkte und Mute löschen |
| `/automod mute <spieler> <dauer> [grund]` | OP | z. B. `10m`, `1h`, `perm` |
| `/automod unmute <spieler>` | OP | |
| `/automod owner <x y z>` | OP | Wer hat diesen Block gesetzt? |
| `/automod trust <spieler>` | alle | darf deine Blöcke/Kisten nutzen |
| `/automod untrust <spieler>` | alle | |
| `/automod trustlist` | alle | |
| `/automod trusts [spieler]` | OP | wer vertraut wem (alle oder ein Spieler) |
| `/automod note <spieler> <text>` | OP | Admin-Notiz anlegen |
| `/automod notes <spieler>` | OP | Notizen anzeigen |
| `/automod delnote <spieler> <nr>` | OP | Notiz löschen |
| `/report <spieler> <grund>` | alle | Spieler an die Admins melden |

OPs (Level 2) sind standardmäßig von Filter und Strafen ausgenommen (`exemptOps`).

## Konfiguration

`config/simpleautomod.json` wird beim ersten Start angelegt. Nach Änderungen `/automod reload`.
Wichtige Felder:

- `general.discordWebhook`: Webhook-URL aus Discord (Kanal → Integrationen → Webhooks)
- `chat.blockedWords`: Wortliste, `*` am Ende = beliebige Endung
- `xray.ores`: Erzgruppen mit `maxVeins`
- `grief.maxForeignBlocks`, `grief.windowMinutes`, `grief.ignoreBlocks`
- `strikes.escalation`: Stufen mit `points`, `action` (`warn`, `mute`, `kick`, `jail`, `command`), `duration`, `command`
- `strikes.jailCommand`: Standard `jail {player} {duration} AutoMod: {reason}`. Bei mehreren
  Jails ohne `default` den Jail-Namen eintragen, z. B. `jail {player} zelle1 {duration} AutoMod: {reason}`

## Grenzen

- Blockbesitz gibt es erst ab Installation; ältere Bauten gelten als „unbekannt“.
- Explosionen, Kolben und Lava werden nicht als Grief gewertet (nur Abbauen).
- Private Nachrichten (`/msg`, `/tell`) werden nicht gefiltert.
- X-Ray-Meldungen sind ein **Verdacht**: immer selbst nachsehen, bevor bestraft wird.

## Installation

Jar in den `mods`-Ordner des Servers. Voraussetzung: Fabric API, Java 25.
Optional: SimpleJail für die Jail-Stufen.
