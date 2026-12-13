# 📝 Notizblock

Einfache Notizen wie bei Simplenote – im Bordeaux-Stil, für **Mac** und **Android** (Handy und Tablet).
Kostenlos, ohne Werbung, ohne Konto bei irgendeinem Anbieter.

## Herunterladen
Unter **Releases** liegen immer die neuesten Dateien:

| Datei | Für |
|---|---|
| `Notizblock.dmg` | Mac (Apple-Chip und Intel), macOS 12 oder neuer |
| `Notizblock-Mac.zip` | Mac, falls die DMG nicht will |
| `Notizblock.apk` | Android 6 und neuer |

## Was es kann
- Tippen und fertig – alles wird sofort gespeichert, der erste Satz ist der Titel
- **Suche** über alle Notizen (auch `tag:name`), Treffer werden markiert
- **Tags**, **Anheften**, **Papierkorb** mit Wiederherstellen
- **Markdown-Vorschau** (Überschriften, fett, Links, Listen …)
- **Checklisten** zum Abhaken (`- [ ]`), Listen laufen beim Zeilenumbruch automatisch weiter
- **Teilen**, **Kopieren**; auf Android: Text aus anderen Apps über *Teilen → Notizblock* als Notiz speichern
- **Simplenote-Import**: die Export-ZIP oder die `notes.json` darin – alle Notizen mit Tags, angehefteten Notizen, Papierkorb, Markdown-Einstellung und Datum; alle übrigen Felder bleiben erhalten und kommen beim Export wieder mit
- **Export** (alle, ohne Papierkorb oder nur ein Tag):
  - Simplenote-Sicherung (.json) – wieder einlesbar, auch in Simplenote
  - ZIP mit einer .txt pro Notiz (wie der Simplenote-Export) oder einer .md pro Notiz mit Titel/Datum/Tags (z. B. für Obsidian)
  - alles in einer Textdatei, oder als Webseite zum Drucken/PDF
  - einzelne Notiz als .txt, .md oder .html
- **Abgleich zwischen Geräten** – wählbar in den Einstellungen:
  - **Google Drive** (Ordner „Notizblock“ in deinem Drive, die App sieht nur ihre eigenen Dateien)
  - **Eigener Server** per WebDAV (Raspberry Pi, NAS …)
  - **Ordner** (z. B. ein eingebundenes Server-Laufwerk am Mac)

## Simplenote-Notizen holen
1. In Simplenote (Web oder App): *Einstellungen → Werkzeuge → Notizen exportieren*. Es kommt eine ZIP-Datei.
2. Im Notizblock: *Einstellungen → Importieren …* und die ZIP wählen. Fertig.

## Google Drive einrichten (einmalig, ca. 10 Minuten)
Google verlangt, dass jede App einen eigenen Zugangsschlüssel hat. Den legst du so an:

1. <https://console.cloud.google.com> öffnen, mit deinem Google-Konto anmelden, oben **Neues Projekt** → Name „Notizblock“.
2. **APIs & Dienste → Bibliothek** → „Google Drive API“ suchen → **Aktivieren**.
3. **Google Auth Platform → Branding / Zielgruppe**: App-Name „Notizblock“, deine E-Mail eintragen, Zielgruppe **Extern**.
   Danach unter *Zielgruppe* auf **App veröffentlichen** klicken (sonst läuft die Anmeldung nach 7 Tagen ab).
   Eine Prüfung durch Google ist nicht nötig, weil die App nur auf ihren eigenen Bereich zugreift.
4. **Clients → Client erstellen** → Anwendungstyp **Fernseher und Geräte mit begrenzter Eingabe** → Erstellen.
   Du bekommst eine **Client-ID** und einen **Clientschlüssel (Secret)**.
5. Entweder in der App unter *Einstellungen → Google Drive → Eigener Google-Zugangsschlüssel* eintragen,
   oder einmal hier im Repo unter *Settings → Secrets and variables → Actions* als
   `GOOGLE_CLIENT_ID` und `GOOGLE_CLIENT_SECRET` hinterlegen – dann ist der Schlüssel in jeder neuen Version schon eingebaut.
6. In der App **Mit Google anmelden**: Es erscheint ein Code, den du auf google.com/device eingibst. Auf jedem Gerät einmal.

## Erster Start
**Mac:** Die App ist nicht bei Apple registriert. Beim ersten Öffnen:
*Systemeinstellungen → Datenschutz & Sicherheit → „Dennoch öffnen“.*

**Android:** APK öffnen und Installation aus dieser Quelle erlauben.

Die Notizen liegen am Mac unter `~/Library/Application Support/Notizblock/` (Menü *Ablage → Datenordner im Finder zeigen*).

## Aufbau
- `web/index.html` – gemeinsame Oberfläche und Abgleich-Logik für beide Apps
- `mac/` – Mac-App (Swift, WKWebView)
- `android/` – Android-App (Java, WebView)
- `tools/make_icons.py` – zeichnet das App-Symbol
- `.github/workflows/build.yml` – baut bei jedem Push DMG + APK und legt ein Release an
