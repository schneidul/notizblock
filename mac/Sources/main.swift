import Cocoa
import WebKit
import UniformTypeIdentifiers

// Notizblock – native Mac-App.
// Die Oberfläche ist dieselbe wie in der Android-App (index.html).
// Die App speichert die Notizen in ~/Library/Application Support/Notizblock
// und erledigt für die Oberfläche Netzwerk, Dateien und Teilen.

let burgundy = NSColor(srgbRed: 0x5E / 255.0, green: 0x1A / 255.0, blue: 0x2B / 255.0, alpha: 1)

final class AppDelegate: NSObject, NSApplicationDelegate, WKNavigationDelegate, WKScriptMessageHandler {
    var window: NSWindow!
    var web: WKWebView!
    var pageReady = false
    var backedUp = false

    lazy var dataDir: URL = {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let d = base.appendingPathComponent("Notizblock", isDirectory: true)
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }()
    var dataFile: URL { dataDir.appendingPathComponent("notizen.json") }

    func applicationDidFinishLaunching(_ note: Notification) {
        buildMenu()

        let config = WKWebViewConfiguration()
        config.userContentController.add(self, name: "bridge")
        config.websiteDataStore = .default()

        web = WKWebView(frame: .zero, configuration: config)
        web.navigationDelegate = self
        web.setValue(false, forKey: "drawsBackground")

        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1100, height: 760),
                          styleMask: [.titled, .closable, .miniaturizable, .resizable],
                          backing: .buffered, defer: false)
        window.title = "Notizblock"
        window.titlebarAppearsTransparent = true
        window.backgroundColor = burgundy
        window.minSize = NSSize(width: 380, height: 480)
        window.contentView = web
        window.setFrameAutosaveName("NotizblockHauptfenster")
        if !window.setFrameUsingName("NotizblockHauptfenster") { window.center() }
        window.makeKeyAndOrderFront(nil)

        if let index = Bundle.main.url(forResource: "index", withExtension: "html") {
            web.loadFileURL(index, allowingReadAccessTo: index.deletingLastPathComponent())
        }
        NSApp.activate(ignoringOtherApps: true)
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ app: NSApplication) -> Bool { true }
    func applicationDidBecomeActive(_ notification: Notification) { if pageReady { emit(["type": "resume"]) } }

    // Simplenote-Export per "Öffnen mit …" oder aufs Dock-Symbol gezogen
    func application(_ application: NSApplication, open urls: [URL]) {
        // wird über den Import-Dialog der Oberfläche abgewickelt
        if pageReady { emit(["type": "action", "action": "import"]) }
    }

    // MARK: Brücke

    func userContentController(_ ucc: WKUserContentController, didReceive message: WKScriptMessage) {
        guard let s = message.body as? String, let d = s.data(using: .utf8),
              let o = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
              let cmd = o["cmd"] as? String else { return }
        let id = o["id"] as? Int ?? 0
        switch cmd {
        case "ready": pageReady = true
        case "load":
            let text = try? String(contentsOf: dataFile, encoding: .utf8)
            reply(id, ["data": text ?? NSNull()])
        case "store": store(o["data"] as? String ?? "")
        case "http": http(id, o)
        case "import": importFiles(id)
        case "export":
            let data: Data
            if let b = o["b64"] as? String, let d = Data(base64Encoded: b) { data = d }
            else { data = (o["text"] as? String ?? "").data(using: .utf8) ?? Data() }
            save(data, name: o["name"] as? String ?? "Notizblock.json")
        case "copy":
            NSPasteboard.general.clearContents()
            NSPasteboard.general.setString(o["text"] as? String ?? "", forType: .string)
            emit(["type": "toast", "msg": "Kopiert"])
        case "share": share(o["text"] as? String ?? "")
        case "open":
            if let u = URL(string: o["url"] as? String ?? ""), ["http", "https", "mailto"].contains(u.scheme ?? "") { NSWorkspace.shared.open(u) }
        case "folder.pick": pickFolder(id)
        case "folder.read": folderRead(id, o)
        case "folder.write": folderWrite(id, o)
        default: break
        }
    }

    func emit(_ msg: [String: Any]) {
        let run = { [weak self] in
            guard let self = self,
                  let d = try? JSONSerialization.data(withJSONObject: msg),
                  let js = String(data: d, encoding: .utf8) else { return }
            self.web.evaluateJavaScript("window.onNative&&window.onNative(\(js))", completionHandler: nil)
        }
        if Thread.isMainThread { run() } else { DispatchQueue.main.async(execute: run) }
    }
    func reply(_ id: Int, _ data: [String: Any]) {
        var m = data; m["type"] = "reply"; m["id"] = id; emit(m)
    }
    func fail(_ id: Int, _ msg: String) { reply(id, ["error": msg]) }

    // MARK: Speichern

    private func store(_ text: String) {
        guard !text.isEmpty else { return }
        let fm = FileManager.default
        // einmal pro Start eine Sicherheitskopie des alten Stands
        if !backedUp, fm.fileExists(atPath: dataFile.path) {
            let bak = dataDir.appendingPathComponent("notizen-vorher.json")
            try? fm.removeItem(at: bak)
            try? fm.copyItem(at: dataFile, to: bak)
            backedUp = true
        }
        do { try text.write(to: dataFile, atomically: true, encoding: .utf8) }
        catch { emit(["type": "toast", "msg": "Speichern ging nicht: \(error.localizedDescription)"]) }
    }

    // MARK: Netzwerk

    private func http(_ id: Int, _ o: [String: Any]) {
        guard let u = URL(string: o["url"] as? String ?? "") else { fail(id, "Ungültige Adresse"); return }
        var req = URLRequest(url: u, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 30)
        req.httpMethod = o["method"] as? String ?? "GET"
        for (k, v) in (o["headers"] as? [String: Any] ?? [:]) { req.setValue("\(v)", forHTTPHeaderField: k) }
        if let b = o["body"] as? String { req.httpBody = b.data(using: .utf8) }
        URLSession.shared.dataTask(with: req) { [weak self] data, resp, err in
            if let err = err { self?.fail(id, "Keine Verbindung: \(err.localizedDescription)"); return }
            let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
            let body = data.flatMap { String(data: $0, encoding: .utf8) } ?? ""
            self?.reply(id, ["status": status, "body": body])
        }.resume()
    }

    // MARK: Import (Simplenote-ZIP, notes.json, Textdateien)

    private func importFiles(_ id: Int) {
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.allowsMultipleSelection = true
        var types: [UTType] = [.json, .plainText, .zip, .text]
        if let md = UTType(filenameExtension: "md") { types.append(md) }
        panel.allowedContentTypes = types
        panel.prompt = "Importieren"
        panel.message = "Simplenote-Export (ZIP oder notes.json) oder Textdateien wählen"
        panel.beginSheetModal(for: window) { [weak self] resp in
            guard let self = self else { return }
            guard resp == .OK else { self.reply(id, ["cancel": true]); return }
            let urls = panel.urls
            DispatchQueue.global(qos: .userInitiated).async {
                var files: [[String: Any]] = []
                for u in urls {
                    if u.pathExtension.lowercased() == "zip" { files += self.readZip(u) }
                    else if let f = self.readText(u, name: u.lastPathComponent) { files.append(f) }
                }
                self.reply(id, ["files": files])
            }
        }
    }

    private func readText(_ u: URL, name: String) -> [String: Any]? {
        guard let d = try? Data(contentsOf: u) else { return nil }
        let text = String(data: d, encoding: .utf8) ?? String(data: d, encoding: .isoLatin1) ?? ""
        let mtime = ((try? u.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? Date()).timeIntervalSince1970 * 1000
        return ["name": name, "text": text, "mtime": mtime]
    }

    private func readZip(_ zip: URL) -> [[String: Any]] {
        let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("notizblock-" + UUID().uuidString)
        try? FileManager.default.createDirectory(at: tmp, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmp) }
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/ditto")
        p.arguments = ["-x", "-k", zip.path, tmp.path]
        do { try p.run(); p.waitUntilExit() } catch { return [] }
        var out: [[String: Any]] = []
        if let en = FileManager.default.enumerator(at: tmp, includingPropertiesForKeys: nil) {
            for case let u as URL in en {
                let ext = u.pathExtension.lowercased()
                guard ["json", "txt", "md"].contains(ext), !u.path.contains("__MACOSX") else { continue }
                if let f = readText(u, name: u.lastPathComponent) { out.append(f) }
            }
        }
        return out
    }

    // MARK: Ordner-Abgleich

    private func pickFolder(_ id: Int) {
        let panel = NSOpenPanel()
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.canCreateDirectories = true
        panel.allowsMultipleSelection = false
        panel.prompt = "Diesen Ordner nehmen"
        panel.message = "Ordner für den Abgleich wählen (z. B. ein Server-Laufwerk)"
        panel.beginSheetModal(for: window) { [weak self] resp in
            guard resp == .OK, let u = panel.url else { self?.reply(id, ["cancel": true]); return }
            self?.reply(id, ["path": u.path, "label": u.lastPathComponent])
        }
    }

    private func folderRead(_ id: Int, _ o: [String: Any]) {
        let dir = URL(fileURLWithPath: o["path"] as? String ?? "", isDirectory: true)
        var isDir: ObjCBool = false
        guard FileManager.default.fileExists(atPath: dir.path, isDirectory: &isDir), isDir.boolValue else {
            fail(id, "Ordner nicht erreichbar – ist das Laufwerk verbunden?"); return
        }
        let f = dir.appendingPathComponent(o["name"] as? String ?? "notizblock.json")
        if !FileManager.default.fileExists(atPath: f.path) { reply(id, ["text": NSNull()]); return }
        do { reply(id, ["text": try String(contentsOf: f, encoding: .utf8)]) }
        catch { fail(id, "Lesen ging nicht: \(error.localizedDescription)") }
    }

    private func folderWrite(_ id: Int, _ o: [String: Any]) {
        let dir = URL(fileURLWithPath: o["path"] as? String ?? "", isDirectory: true)
        let f = dir.appendingPathComponent(o["name"] as? String ?? "notizblock.json")
        do { try (o["text"] as? String ?? "").write(to: f, atomically: true, encoding: .utf8); reply(id, ["ok": true]) }
        catch { fail(id, "Schreiben ging nicht: \(error.localizedDescription)") }
    }

    // MARK: Teilen / Sichern

    private func share(_ text: String) {
        let picker = NSSharingServicePicker(items: [text])
        let r = NSRect(x: web.bounds.maxX - 160, y: web.bounds.maxY - 40, width: 2, height: 2)
        picker.show(relativeTo: r, of: web, preferredEdge: .minY)
    }

    private func save(_ data: Data, name: String) {
        let panel = NSSavePanel()
        if let t = UTType(filenameExtension: (name as NSString).pathExtension) { panel.allowedContentTypes = [t] }
        panel.nameFieldStringValue = name
        panel.canCreateDirectories = true
        panel.beginSheetModal(for: window) { [weak self] resp in
            guard resp == .OK, let u = panel.url else { return }
            do {
                try data.write(to: u, options: .atomic)
                self?.emit(["type": "toast", "msg": "Gespeichert: \(u.lastPathComponent)"])
            } catch {
                self?.emit(["type": "toast", "msg": "Speichern ging nicht: \(error.localizedDescription)"])
            }
        }
    }

    // Links nach außen im normalen Browser öffnen
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        if let url = action.request.url, url.scheme != "file", url.scheme != "about" {
            NSWorkspace.shared.open(url)
            decisionHandler(.cancel)
            return
        }
        decisionHandler(.allow)
    }

    // MARK: Menü

    @objc func actNew(_ s: Any?) { emit(["type": "action", "action": "new"]) }
    @objc func actFind(_ s: Any?) { emit(["type": "action", "action": "find"]) }
    @objc func actSync(_ s: Any?) { emit(["type": "action", "action": "sync"]) }
    @objc func actSettings(_ s: Any?) { emit(["type": "action", "action": "settings"]) }
    @objc func actImport(_ s: Any?) { emit(["type": "action", "action": "import"]) }
    @objc func actExport(_ s: Any?) { emit(["type": "action", "action": "export"]) }
    @objc func actPreview(_ s: Any?) { emit(["type": "action", "action": "preview"]) }
    @objc func zoomIn(_ s: Any?) { emit(["type": "action", "action": "zoomIn"]) }
    @objc func zoomOut(_ s: Any?) { emit(["type": "action", "action": "zoomOut"]) }
    @objc func zoomReset(_ s: Any?) { emit(["type": "action", "action": "zoomReset"]) }
    @objc func reload(_ sender: Any?) { pageReady = false; web.reload() }
    @objc func showData(_ s: Any?) { NSWorkspace.shared.activateFileViewerSelecting([dataFile]) }

    private func add(_ m: NSMenu, _ title: String, _ sel: Selector, _ key: String, _ mods: NSEvent.ModifierFlags = .command) {
        let i = m.addItem(withTitle: title, action: sel, keyEquivalent: key)
        i.keyEquivalentModifierMask = mods
        i.target = self
    }

    private func buildMenu() {
        let main = NSMenu()

        let appItem = NSMenuItem()
        let appMenu = NSMenu()
        appMenu.addItem(withTitle: "Über Notizblock", action: #selector(NSApplication.orderFrontStandardAboutPanel(_:)), keyEquivalent: "")
        appMenu.addItem(.separator())
        add(appMenu, "Einstellungen …", #selector(actSettings(_:)), ",")
        appMenu.addItem(.separator())
        appMenu.addItem(withTitle: "Notizblock ausblenden", action: #selector(NSApplication.hide(_:)), keyEquivalent: "h")
        appMenu.addItem(.separator())
        appMenu.addItem(withTitle: "Notizblock beenden", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        appItem.submenu = appMenu
        main.addItem(appItem)

        let fileItem = NSMenuItem()
        let file = NSMenu(title: "Ablage")
        add(file, "Neue Notiz", #selector(actNew(_:)), "n")
        file.addItem(.separator())
        add(file, "Jetzt abgleichen", #selector(actSync(_:)), "s")
        file.addItem(.separator())
        add(file, "Simplenote / Sicherung importieren …", #selector(actImport(_:)), "o")
        add(file, "Exportieren …", #selector(actExport(_:)), "e", [.command, .shift])
        add(file, "Datenordner im Finder zeigen", #selector(showData(_:)), "")
        fileItem.submenu = file
        main.addItem(fileItem)

        let editItem = NSMenuItem()
        let edit = NSMenu(title: "Bearbeiten")
        edit.addItem(withTitle: "Widerrufen", action: Selector(("undo:")), keyEquivalent: "z")
        edit.addItem(withTitle: "Wiederholen", action: Selector(("redo:")), keyEquivalent: "Z")
        edit.addItem(.separator())
        edit.addItem(withTitle: "Ausschneiden", action: #selector(NSText.cut(_:)), keyEquivalent: "x")
        edit.addItem(withTitle: "Kopieren", action: #selector(NSText.copy(_:)), keyEquivalent: "c")
        edit.addItem(withTitle: "Einsetzen", action: #selector(NSText.paste(_:)), keyEquivalent: "v")
        edit.addItem(withTitle: "Alles auswählen", action: #selector(NSText.selectAll(_:)), keyEquivalent: "a")
        edit.addItem(.separator())
        add(edit, "Suchen", #selector(actFind(_:)), "f")
        editItem.submenu = edit
        main.addItem(editItem)

        let viewItem = NSMenuItem()
        let view = NSMenu(title: "Darstellung")
        add(view, "Markdown-Vorschau", #selector(actPreview(_:)), "p", [.command, .shift])
        view.addItem(.separator())
        add(view, "Schrift größer", #selector(zoomIn(_:)), "+")
        add(view, "Schrift kleiner", #selector(zoomOut(_:)), "-")
        add(view, "Originalgröße", #selector(zoomReset(_:)), "0")
        view.addItem(.separator())
        add(view, "Neu laden", #selector(reload(_:)), "r")
        viewItem.submenu = view
        main.addItem(viewItem)

        let winItem = NSMenuItem()
        let win = NSMenu(title: "Fenster")
        win.addItem(withTitle: "Im Dock ablegen", action: #selector(NSWindow.performMiniaturize(_:)), keyEquivalent: "m")
        win.addItem(withTitle: "Zoomen", action: #selector(NSWindow.performZoom(_:)), keyEquivalent: "")
        win.addItem(withTitle: "Fenster schließen", action: #selector(NSWindow.performClose(_:)), keyEquivalent: "w")
        winItem.submenu = win
        main.addItem(winItem)
        NSApp.windowsMenu = win

        NSApp.mainMenu = main
    }
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.regular)
app.run()
