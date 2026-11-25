# Toasty Builder (Fabric 1.21.11)

Baut `.litematic`-Schematics automatisch aus deinem Inventar – Block für Block, von unten nach oben, in Reichweite.

## Benutzung
1. `.litematic` in `.minecraft/schematics/` legen (Unterordner gehen).
2. `/autobuild load <datei>` – Ursprung = deine aktuelle Position.
3. Optional ausrichten: `/autobuild origin <x y z>`, `/autobuild move <dx dy dz>`, `/autobuild rotate <0|90|180|270>`.
   Tipp: Ursprung aus Litematicas Placement-Menü übernehmen, dann passt es exakt zur Vorschau.
4. **P** (oder `/autobuild start|stop`) – läuft, solange du in der Nähe stehst.

## Befehle (`/autobuild` oder `/ab`)
| Befehl | Funktion |
|---|---|
| `list` | alle Schematics |
| `load <datei>` / `unload` | laden / entladen |
| `start` / `stop` | Auto-Bau an/aus |
| `origin [x y z]` | Ursprung setzen (ohne Werte: deine Position) |
| `move <dx dy dz>` | Ursprung verschieben |
| `rotate <grad>` | Drehung im Uhrzeigersinn |
| `speed <1-8>` | Blöcke pro Platzier-Tick (Standard 1) |
| `delay <0-20>` | Pause nach dem Platzieren in Ticks (Standard 1) |
| `silent <true/false>` | Kamera dreht sich nicht mit (Standard an) |
| `walk <true/false>` | automatisch laufen, springen, hochbauen (Standard an) |
| `hud <true/false>` | Fortschritts-HUD |
| `missing` | Materialliste: was noch fehlt (Inventar abgezogen) |

## Verhalten
- **Bewegung:** läuft selbst zum nächsten offenen Block (tiefste Schicht zuerst), springt Stufen hoch und baut sich nach oben (springen + Block unter sich), wenn ein Ziel höher als 3 Blöcke ist. Hochbau-Blöcke: passender Schematic-Block, sonst Cobblestone/Dirt/Netherrack/Stein … aus dem Inventar – diese Gerüst-Säulen bleiben stehen.
- Keine Wegfindung: läuft geradeaus; springt nicht über Abgründe > 3 Blöcke oder in Lava/Feuer/Kakteen. Steckt er fest, überspringt er das Ziel kurz und nimmt ein anderes.
- Nimmt Items aus Hotbar oder Inventar (tauscht sie in den aktuellen Slot).
- Richtung (Treppen, Stämme, Öfen, Kolben, Stufen oben/unten, Türen …) wird per Simulation der Vanilla-Platzierung getroffen.
- Doppelstufen werden in zwei Schritten gesetzt.
- Baut nichts ab: falsche Blöcke werden nur im HUD als „falsch“ gezählt.
- Klickt keine Truhen/Türen/Werkbänke als Stützblock an (außer du schleichst).
- Pausiert in Menüs. Letztes Schematic + Ursprung werden gespeichert und beim Joinen pausiert wieder geladen.

Einstellungen: `config/toastybuilder.properties`.
