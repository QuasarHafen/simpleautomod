# Changelog

## [1.1.1]
- Auto-Reconnect-Erkennung für den NoRisk Client (Abstände 5 s, 10 s, 15 s, 30 s, 60 s):
  „wahrscheinlich“ bei Login rund 5 s nach dem Abbruch, „sicher“ bei mehreren Stufen in Folge
- Survival: erkennt zusätzlich, ob der Spieler vorher wegen AFK-Timeout gekickt wurde
- Neues **Velocity-Plugin** (`simpleautomod-velocity`): erkennt Auto-Reconnects schon am Proxy,
  mit Kick-Grund, eigener Config, Log und Discord-Webhook
- Optional: erkannte Auto-Reconnects (z. B. nach AFK-Kick) für eine Zeit ablehnen
- Neuer Config-Bereich `reconnect`

## [1.1.0]
- `/automod trusts [spieler]`: Admins sehen, wer wem bei der Grief-Erkennung vertraut
- `/report <spieler> <grund>` für alle Spieler (Cooldown, Meldung ingame/Log/Discord)
- Meldung beim ersten Join und Begrüßungsnachricht für neue Spieler
- Lava, Feuer und TNT an fremden Bauten werden gemeldet
- PvP- und Haustier-Kills werden gemeldet, Haustier-Kills geben Strafpunkte
- Admin-Notizen pro Spieler (`/automod note`, `notes`, `delnote`)
- Regelmäßige Ankündigungen im Chat
- Neue Config-Bereiche: `reports`, `joins`, `danger`, `kills`, `announcements`

## [1.0.0]
- Erste Version: Chat-Filter (Schimpfwörter, Spam, Caps, Werbung), Mute, Anti-X-Ray,
  Grief-Erkennung über Blockbesitz, Strafpunkte mit Eskalation (Verwarnung, Mute, Kick,
  SimpleJail, eigener Befehl), Meldungen ingame, in `logs/automod.log` und per Discord-Webhook.
