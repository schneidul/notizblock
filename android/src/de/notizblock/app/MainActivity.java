package de.notizblock.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Notizblock – einfache Notizen im Bordeaux-Stil.
 * Die Oberfläche ist dieselbe HTML-Seite wie in der Mac-App (assets/index.html);
 * diese Klasse speichert, holt Daten aus dem Netz und kümmert sich um Dateien.
 */
public class MainActivity extends Activity {
    static final int REQ_IMPORT = 2;
    static final int REQ_EXPORT = 3;
    static final int REQ_FOLDER = 4;

    WebView web;
    boolean pageReady = false;
    int importId, folderId;
    byte[] pendingExport;
    String pendingShare;   // per "Teilen" hereingekommener Text

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Window w = getWindow();
        w.setStatusBarColor(0xFF5E1A2B);
        w.setNavigationBarColor(0xFF4A1220);

        web = new WebView(this);
        web.setBackgroundColor(0xFFF6EFEC);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url.startsWith("file:///android_asset/")) return false;
                openUrl(url);
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient());
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
        takeIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        takeIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pageReady) emit("resume");
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.onBack?window.onBack():false", new ValueCallback<String>() {
            public void onReceiveValue(String v) {
                if (!"true".equals(v)) finish();
            }
        });
    }

    void takeIntent(Intent i) {
        if (i == null || !Intent.ACTION_SEND.equals(i.getAction())) return;
        String t = i.getStringExtra(Intent.EXTRA_TEXT);
        String subj = i.getStringExtra(Intent.EXTRA_SUBJECT);
        if (t == null) return;
        if (subj != null && !subj.isEmpty() && !t.startsWith(subj)) t = subj + "\n\n" + t;
        i.setAction(Intent.ACTION_MAIN);
        if (pageReady) emitText(t); else pendingShare = t;
    }

    void emitText(String t) {
        try { JSONObject o = new JSONObject(); o.put("type", "newText"); o.put("text", t); emit(o); } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------ Brücke zur Oberfläche
    public class Bridge {
        @JavascriptInterface
        public void post(final String json) {
            runOnUiThread(new Runnable() { public void run() { handle(json); } });
        }
    }

    void handle(String json) {
        int id = 0;
        try {
            final JSONObject o = new JSONObject(json);
            String cmd = o.optString("cmd");
            id = o.optInt("id");
            switch (cmd) {
                case "ready":
                    pageReady = true;
                    if (pendingShare != null) { emitText(pendingShare); pendingShare = null; }
                    break;
                case "load": reply(id, "data", readData()); break;
                case "store": writeData(o.optString("data")); break;
                case "http": http(id, o); break;
                case "import": pickImport(id); break;
                case "export": {
                    byte[] b = o.has("b64") ? android.util.Base64.decode(o.optString("b64"), android.util.Base64.DEFAULT)
                            : o.optString("text").getBytes(StandardCharsets.UTF_8);
                    export(b, o.optString("name", "Notizblock.json"), o.optString("mime", "application/octet-stream"));
                    break;
                }
                case "copy": copy(o.optString("text")); break;
                case "share": share(o.optString("text")); break;
                case "open": openUrl(o.optString("url")); break;
                case "folder.pick": pickFolder(id); break;
                case "folder.read": folderRead(id, o.optString("path"), o.optString("name")); break;
                case "folder.write": folderWrite(id, o.optString("path"), o.optString("name"), o.optString("text")); break;
            }
        } catch (Exception e) {
            if (id != 0) fail(id, e.getMessage());
        }
    }

    void emit(final JSONObject o) {
        runOnUiThread(new Runnable() {
            public void run() {
                if (web != null) web.evaluateJavascript("window.onNative&&window.onNative(" + o.toString() + ")", null);
            }
        });
    }

    void emit(String type, Object... kv) {
        try {
            JSONObject o = new JSONObject();
            o.put("type", type);
            for (int i = 0; i + 1 < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
            emit(o);
        } catch (Exception ignored) { }
    }

    void reply(int id, Object... kv) {
        Object[] all = new Object[kv.length + 2];
        all[0] = "id"; all[1] = id;
        System.arraycopy(kv, 0, all, 2, kv.length);
        emit("reply", all);
    }

    void fail(int id, String msg) { reply(id, "error", msg == null ? "Unbekannter Fehler" : msg); }

    // ------------------------------------------------------------ Speichern (App-interner Speicher)
    File dataFile() { return new File(getFilesDir(), "notizen.json"); }

    Object readData() {
        File f = dataFile();
        if (!f.exists()) return JSONObject.NULL;
        try (InputStream in = new java.io.FileInputStream(f)) { return readAll(in); }
        catch (Exception e) { return JSONObject.NULL; }
    }

    void writeData(String text) {
        if (text == null || text.isEmpty()) return;
        File tmp = new File(getFilesDir(), "notizen.tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            emit("toast", "msg", "Speichern ging nicht: " + e.getMessage());
            return;
        }
        if (!tmp.renameTo(dataFile())) {
            dataFile().delete();
            tmp.renameTo(dataFile());
        }
    }

    static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------ Netzwerk
    void http(final int id, final JSONObject o) {
        new Thread(new Runnable() {
            public void run() {
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(o.getString("url")).openConnection();
                    c.setConnectTimeout(20000);
                    c.setReadTimeout(30000);
                    c.setUseCaches(false);
                    String method = o.optString("method", "GET");
                    if ("PATCH".equals(method)) {   // kann HttpURLConnection nicht direkt
                        c.setRequestMethod("POST");
                        c.setRequestProperty("X-HTTP-Method-Override", "PATCH");
                    } else c.setRequestMethod(method);
                    JSONObject h = o.optJSONObject("headers");
                    if (h != null) for (Iterator<String> it = h.keys(); it.hasNext(); ) {
                        String k = it.next();
                        c.setRequestProperty(k, h.getString(k));
                    }
                    if (!o.isNull("body") && o.has("body")) {
                        byte[] b = o.getString("body").getBytes(StandardCharsets.UTF_8);
                        c.setDoOutput(true);
                        c.setFixedLengthStreamingMode(b.length);
                        try (OutputStream out = c.getOutputStream()) { out.write(b); }
                    }
                    int status = c.getResponseCode();
                    InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
                    String body = in == null ? "" : readAll(in);
                    reply(id, "status", status, "body", body);
                } catch (Exception e) {
                    fail(id, "Keine Verbindung: " + e.getMessage());
                } finally {
                    if (c != null) c.disconnect();
                }
            }
        }).start();
    }

    // ------------------------------------------------------------ Import / Export
    void pickImport(int id) {
        importId = id;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(i, REQ_IMPORT); }
        catch (ActivityNotFoundException e) { fail(id, "Keine Dateiauswahl gefunden"); }
    }

    void readImport(final Intent data) {
        final int id = importId;
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONArray files = new JSONArray();
                    if (data.getClipData() != null) {
                        for (int k = 0; k < data.getClipData().getItemCount(); k++) readUri(data.getClipData().getItemAt(k).getUri(), files);
                    } else if (data.getData() != null) readUri(data.getData(), files);
                    reply(id, "files", files);
                } catch (Exception e) {
                    fail(id, e.getMessage());
                }
            }
        }).start();
    }

    void readUri(Uri u, JSONArray files) throws Exception {
        String name = nameOf(u);
        ContentResolver cr = getContentResolver();
        byte[] head = new byte[2];
        try (InputStream in = cr.openInputStream(u)) { if (in.read(head) < 2) head = new byte[2]; }
        boolean zip = name.toLowerCase().endsWith(".zip") || (head[0] == 'P' && head[1] == 'K');
        if (zip) {
            try (ZipInputStream z = new ZipInputStream(cr.openInputStream(u))) {
                ZipEntry e;
                while ((e = z.getNextEntry()) != null) {
                    String n = e.getName();
                    String low = n.toLowerCase();
                    if (e.isDirectory() || low.contains("__macosx")) continue;
                    if (!(low.endsWith(".json") || low.endsWith(".txt") || low.endsWith(".md"))) continue;
                    JSONObject f = new JSONObject();
                    f.put("name", n.substring(n.lastIndexOf('/') + 1));
                    f.put("text", readAll(z));
                    if (e.getTime() > 0) f.put("mtime", e.getTime());
                    files.put(f);
                }
            }
        } else {
            try (InputStream in = cr.openInputStream(u)) {
                JSONObject f = new JSONObject();
                f.put("name", name);
                f.put("text", readAll(in));
                files.put(f);
            }
        }
    }

    String nameOf(Uri u) {
        String n = null;
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) n = c.getString(0);
        } catch (Exception ignored) { }
        if (n == null) n = u.getLastPathSegment();
        return n == null ? "Datei" : n;
    }

    void export(byte[] data, String name, String mime) {
        pendingExport = data;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mime);
        i.putExtra(Intent.EXTRA_TITLE, name);
        try { startActivityForResult(i, REQ_EXPORT); }
        catch (ActivityNotFoundException e) { pendingExport = null; emit("toast", "msg", "Keine Dateiablage gefunden"); }
    }

    // ------------------------------------------------------------ Ordner-Abgleich
    void pickFolder(int id) {
        folderId = id;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(i, REQ_FOLDER); }
        catch (ActivityNotFoundException e) { fail(id, "Ordnerauswahl gibt es auf diesem Gerät nicht"); }
    }

    Uri findChild(Uri tree, String name) {
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        try (Cursor c = getContentResolver().query(kids, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            while (c != null && c.moveToNext()) {
                if (name.equals(c.getString(1))) return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0));
            }
        }
        return null;
    }

    void folderRead(final int id, final String path, final String name) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    Uri f = findChild(Uri.parse(path), name);
                    if (f == null) { reply(id, "text", JSONObject.NULL); return; }
                    try (InputStream in = getContentResolver().openInputStream(f)) { reply(id, "text", readAll(in)); }
                } catch (SecurityException e) {
                    fail(id, "Kein Zugriff mehr auf den Ordner – bitte in den Einstellungen neu wählen");
                } catch (Exception e) {
                    fail(id, "Ordner nicht erreichbar: " + e.getMessage());
                }
            }
        }).start();
    }

    void folderWrite(final int id, final String path, final String name, final String text) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    Uri tree = Uri.parse(path);
                    Uri f = findChild(tree, name);
                    if (f == null) {
                        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
                        f = DocumentsContract.createDocument(getContentResolver(), parent, "application/octet-stream", name);
                    }
                    if (f == null) throw new Exception("Datei ließ sich nicht anlegen");
                    try (OutputStream out = getContentResolver().openOutputStream(f, "wt")) {
                        out.write(text.getBytes(StandardCharsets.UTF_8));
                    }
                    reply(id, "ok", true);
                } catch (Exception e) {
                    fail(id, "Schreiben ging nicht: " + e.getMessage());
                }
            }
        }).start();
    }

    // ------------------------------------------------------------ Rückgaben der Auswahl-Dialoge
    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == REQ_IMPORT) {
            if (result == RESULT_OK && data != null) readImport(data);
            else reply(importId, "cancel", true);
        } else if (code == REQ_EXPORT) {
            byte[] bytes = pendingExport;
            pendingExport = null;
            if (result == RESULT_OK && data != null && data.getData() != null && bytes != null) {
                try (OutputStream out = getContentResolver().openOutputStream(data.getData(), "wt")) {
                    out.write(bytes);
                    emit("toast", "msg", "Gespeichert");
                } catch (Exception e) {
                    emit("toast", "msg", "Speichern ging nicht: " + e.getMessage());
                }
            }
        } else if (code == REQ_FOLDER) {
            if (result == RESULT_OK && data != null && data.getData() != null) {
                Uri tree = data.getData();
                try {
                    getContentResolver().takePersistableUriPermission(tree,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                } catch (Exception ignored) { }
                String label = tree.getLastPathSegment();
                try {
                    Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
                    try (Cursor c = getContentResolver().query(doc, new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                        if (c != null && c.moveToFirst()) label = c.getString(0);
                    }
                } catch (Exception ignored) { }
                reply(folderId, "path", tree.toString(), "label", label == null ? "Ordner" : label);
            } else reply(folderId, "cancel", true);
        }
    }

    // ------------------------------------------------------------ Kopieren / Teilen / Links
    void copy(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("Notiz", text));
        if (Build.VERSION.SDK_INT < 33) emit("toast", "msg", "Kopiert");
    }

    void share(String text) {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, text);
        try { startActivity(Intent.createChooser(i, "Notiz teilen mit …")); }
        catch (ActivityNotFoundException e) { Toast.makeText(this, "Keine App zum Teilen gefunden", Toast.LENGTH_SHORT).show(); }
    }

    void openUrl(String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://") || url.startsWith("mailto:"))) return;
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception ignored) { }
    }
}
