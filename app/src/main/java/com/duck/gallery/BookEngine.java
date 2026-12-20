package com.duck.gallery;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.*;
import org.xml.sax.helpers.DefaultHandler;

/** Opens EPUB, DOCX, RTF, TXT and HTML as {@link Book}. Pure Java. */
final class BookEngine {
    private BookEngine() { }

    static String kind(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        int d = n.lastIndexOf('.');
        String e = d < 0 ? "" : n.substring(d + 1);
        switch (e) {
            case "epub": return "epub";
            case "pdf": return "pdf";
            case "txt": case "text": case "md": case "log": return "txt";
            case "html": case "htm": case "xhtml": return "html";
            case "rtf": return "rtf";
            case "docx": return "docx";
            case "cbz": return "cbz";
            case "cbr": return "cbr";
            default: return null;
        }
    }

    static boolean supported(File f) { return kind(f) != null; }

    /** Opens the book. With metaOnly the chapters are not generated (title, author and cover only). */
    static Book open(File f, File cacheDir, boolean metaOnly) throws IOException {
        String k = kind(f);
        if (k == null) throw new IOException("Formato no compatible");
        Book b = new Book();
        b.format = k.toUpperCase(Locale.ROOT);
        b.title = stripExt(f.getName());
        try {
            switch (k) {
                case "epub": epub(f, b); break;
                case "docx": docx(f, b, cacheDir, metaOnly); break;
                case "rtf": rtf(f, b, cacheDir, metaOnly); break;
                case "txt": txt(f, b, cacheDir, metaOnly); break;
                case "html": html(f, b); break;
                default: throw new IOException("Este formato se abre con el lector de páginas");
            }
        } catch (IOException | RuntimeException e) { b.close(); throw e instanceof IOException ? (IOException) e : new IOException(e); }
        for (Book.Chap c : b.chapters) b.total += c.size;
        return b;
    }

    static String stripExt(String n) { int d = n.lastIndexOf('.'); return (d > 0 ? n.substring(0, d) : n).replace('_', ' ').trim(); }

    static ZipEntry entry(ZipFile z, String name) {
        ZipEntry e = z.getEntry(name);
        if (e != null) return e;
        // some books write names with different case or with percent-encoding
        String dec = decode(name);
        e = z.getEntry(dec);
        if (e != null) return e;
        String low = dec.toLowerCase(Locale.ROOT);
        for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
            ZipEntry x = en.nextElement();
            if (x.getName().toLowerCase(Locale.ROOT).equals(low)) return x;
        }
        return null;
    }

    static String decode(String s) {
        if (s.indexOf('%') < 0) return s;
        try { return java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8"); } catch (Exception e) { return s; }
    }

    static byte[] readAll(InputStream in, int max) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 15];
            for (int n; (n = i.read(buf)) > 0; ) { o.write(buf, 0, n); if (o.size() > max) throw new IOException("Archivo demasiado grande"); }
            return o.toByteArray();
        }
    }

    static String text(ZipFile z, String name, int max) throws IOException {
        ZipEntry e = entry(z, name);
        if (e == null) return null;
        return new String(readAll(z.getInputStream(e), max), StandardCharsets.UTF_8);
    }

    static String esc(String s) {
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&') b.append("&amp;"); else if (c == '<') b.append("&lt;"); else if (c == '>') b.append("&gt;"); else if (c == '"') b.append("&quot;"); else b.append(c);
        }
        return b.toString();
    }

    static String norm(String base, String rel) {
        rel = decode(rel);
        int h = rel.indexOf('#'); if (h >= 0) rel = rel.substring(0, h);
        String p = rel.startsWith("/") ? rel.substring(1) : (base.isEmpty() ? rel : base + rel);
        Deque<String> st = new ArrayDeque<>();
        for (String s : p.split("/")) {
            if (s.isEmpty() || s.equals(".")) continue;
            if (s.equals("..")) { if (!st.isEmpty()) st.removeLast(); } else st.addLast(s);
        }
        return String.join("/", st);
    }

    static String dirOf(String p) { int i = p.lastIndexOf('/'); return i < 0 ? "" : p.substring(0, i + 1); }

    static void sax(InputStream in, DefaultHandler h) throws IOException {
        try {
            SAXParserFactory f = SAXParserFactory.newInstance();
            f.setNamespaceAware(false);
            try { f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false); } catch (Exception ignored) { }
            try { f.setFeature("http://xml.org/sax/features/external-general-entities", false); } catch (Exception ignored) { }
            SAXParser p = f.newSAXParser();
            XMLReader r = p.getXMLReader();
            r.setEntityResolver((pub, sys) -> new InputSource(new StringReader("")));
            r.setContentHandler(h);
            r.parse(new InputSource(in));
        } catch (SAXException | javax.xml.parsers.ParserConfigurationException e) { throw new IOException("XML dañado: " + e.getMessage()); }
    }

    // ================= EPUB =================
    private static final class Item { String id, href, type, props; }

    private static void epub(File f, Book b) throws IOException {
        ZipFile z = new ZipFile(f);
        b.zip = z;
        String cont = text(z, "META-INF/container.xml", 1 << 20);
        if (cont == null) throw new IOException("No es un EPUB válido (falta container.xml)");
        Matcher m = Pattern.compile("full-path\\s*=\\s*\"([^\"]+)\"").matcher(cont);
        if (!m.find()) throw new IOException("EPUB sin paquete OPF");
        String opfPath = decode(m.group(1));
        String opf = text(z, opfPath, 8 << 20);
        if (opf == null) throw new IOException("EPUB sin archivo OPF");
        String base = dirOf(opfPath);
        final Map<String, Item> items = new LinkedHashMap<>();
        final List<String> spine = new ArrayList<>();
        final String[] coverId = {null};
        final StringBuilder[] cur = {null};
        final List<String> creators = new ArrayList<>();
        final String[] title = {null};
        final String[] tocId = {null};
        final String[] dir = {null};
        sax(new ByteArrayInputStream(opf.getBytes(StandardCharsets.UTF_8)), new DefaultHandler() {
            String tag = "";
            @Override public void startElement(String u, String l, String q, Attributes a) {
                String n = q.toLowerCase(Locale.ROOT);
                tag = n;
                if (n.equals("item")) {
                    Item it = new Item();
                    it.id = a.getValue("id"); it.href = a.getValue("href"); it.type = a.getValue("media-type"); it.props = a.getValue("properties");
                    if (it.id != null && it.href != null) items.put(it.id, it);
                } else if (n.equals("itemref")) {
                    if (a.getValue("idref") != null) spine.add(a.getValue("idref"));
                } else if (n.equals("meta") && "cover".equals(a.getValue("name"))) coverId[0] = a.getValue("content");
                else if (n.equals("spine")) { tocId[0] = a.getValue("toc"); dir[0] = a.getValue("page-progression-direction"); }
                else if (n.equals("dc:title") || n.endsWith(":title") && title[0] == null || n.equals("dc:creator") || n.endsWith(":creator")) cur[0] = new StringBuilder();
                else cur[0] = null;
            }
            @Override public void characters(char[] c, int s, int len) { if (cur[0] != null) cur[0].append(c, s, len); }
            @Override public void endElement(String u, String l, String q) {
                String n = q.toLowerCase(Locale.ROOT);
                if (cur[0] != null) {
                    String v = cur[0].toString().trim();
                    if (!v.isEmpty()) { if (n.endsWith("title")) { if (title[0] == null) title[0] = v; } else creators.add(v); }
                    cur[0] = null;
                }
            }
        });
        if (title[0] != null) b.title = title[0];
        b.author = String.join(", ", creators);
        b.rtl = "rtl".equals(dir[0]);
        for (String id : spine) {
            Item it = items.get(id);
            if (it == null) continue;
            String p = norm(base, it.href);
            ZipEntry e = entry(z, p);
            if (e == null) continue;
            if (it.type != null && !it.type.contains("html") && !it.type.contains("xml")) continue;
            if (it.props != null && Arrays.asList(it.props.split("\\s+")).contains("nav")) continue;
            b.chapters.add(new Book.Chap("z/" + e.getName(), Math.max(1, e.getSize())));
        }
        if (b.chapters.isEmpty()) throw new IOException("El EPUB no tiene capítulos");
        // cover
        Item cv = coverId[0] == null ? null : items.get(coverId[0]);
        if (cv == null) for (Item it : items.values()) if (it.props != null && it.props.contains("cover-image")) { cv = it; break; }
        if (cv == null) for (Item it : items.values()) if (it.type != null && it.type.startsWith("image/") && (it.id.toLowerCase(Locale.ROOT).contains("cover") || it.href.toLowerCase(Locale.ROOT).contains("cover"))) { cv = it; break; }
        if (cv != null) {
            ZipEntry e = entry(z, norm(base, cv.href));
            if (e != null && e.getSize() < 12 << 20) try { b.cover = readAll(z.getInputStream(e), 12 << 20); } catch (IOException ignored) { }
        }
        // table of contents
        Item nav = null, ncx = null;
        for (Item it : items.values()) {
            if (it.props != null && Arrays.asList(it.props.split("\\s+")).contains("nav")) nav = it;
            if (it.type != null && it.type.contains("dtbncx")) ncx = it;
        }
        if (ncx == null && tocId[0] != null) ncx = items.get(tocId[0]);
        try {
            if (nav != null) tocFromNav(z, norm(base, nav.href), b);
            if (b.toc.isEmpty() && ncx != null) tocFromNcx(z, norm(base, ncx.href), b);
        } catch (IOException | RuntimeException ignored) { }
    }

    private static final Pattern NAV_TOKEN = Pattern.compile("<(/?)(ol|ul)\\b[^>]*>|<a\\b[^>]*?href\\s*=\\s*[\"']([^\"']*)[\"'][^>]*>(.*?)</a>|<(/?)nav\\b([^>]*)>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static void tocFromNav(ZipFile z, String path, Book b) throws IOException {
        String h = text(z, path, 4 << 20);
        if (h == null) return;
        String base = dirOf(path);
        Matcher m = NAV_TOKEN.matcher(h);
        boolean inToc = false;
        int depth = 0;
        boolean sawToc = false;
        while (m.find()) {
            if (m.group(6) != null || m.group(5) != null) {
                if (m.group(5).isEmpty()) {
                    String attrs = m.group(6);
                    inToc = !sawToc && (attrs.contains("\"toc\"") || attrs.contains("'toc'") || !h.contains("epub:type=\"toc\""));
                    depth = 0;
                } else if (inToc) { inToc = false; sawToc = true; }
                continue;
            }
            if (!inToc) continue;
            if (m.group(2) != null) { depth += m.group(1).isEmpty() ? 1 : -1; continue; }
            String label = clean(m.group(4));
            String href = m.group(3);
            if (label.isEmpty() || href.isEmpty()) continue;
            addToc(b, base, href, label, Math.max(0, depth - 1));
        }
    }

    private static void tocFromNcx(ZipFile z, String path, Book b) throws IOException {
        String h = text(z, path, 4 << 20);
        if (h == null) return;
        String base = dirOf(path);
        Matcher m = Pattern.compile("<(/?)navPoint\\b[^>]*>|<text>(.*?)</text>|<content\\b[^>]*?src\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(h);
        int depth = 0;
        Deque<String> labels = new ArrayDeque<>();
        String pending = null;
        while (m.find()) {
            if (m.group(0).toLowerCase(Locale.ROOT).startsWith("<navpoint")) { depth++; pending = null; }
            else if (m.group(0).toLowerCase(Locale.ROOT).startsWith("</navpoint")) depth--;
            else if (m.group(2) != null) { if (pending == null) pending = clean(m.group(2)); }
            else if (m.group(3) != null && pending != null) { addToc(b, base, m.group(3), pending, Math.max(0, depth - 1)); pending = null; }
        }
    }

    private static void addToc(Book b, String base, String href, String label, int level) {
        String frag = "";
        int hash = href.indexOf('#');
        if (hash >= 0) frag = decode(href.substring(hash + 1));
        String p = "z/" + norm(base, href);
        int ch = b.chapterOf(p);
        if (ch < 0) {
            String low = p.toLowerCase(Locale.ROOT);
            for (int i = 0; i < b.chapters.size(); i++) if (b.chapters.get(i).path.toLowerCase(Locale.ROOT).equals(low)) { ch = i; break; }
        }
        if (ch < 0) return;
        b.toc.add(new Book.Toc(label, ch, frag, level));
        if (b.chapters.get(ch).title.isEmpty()) b.chapters.get(ch).title = label;
    }

    static String clean(String html) {
        String s = html.replaceAll("(?s)<[^>]*>", " ");
        return unescape(s).replaceAll("\\s+", " ").trim();
    }

    static String unescape(String s) {
        if (s.indexOf('&') < 0) return s;
        Matcher m = Pattern.compile("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);").matcher(s);
        StringBuffer o = new StringBuffer();
        while (m.find()) {
            String e = m.group(1), r;
            try {
                if (e.startsWith("#x") || e.startsWith("#X")) r = new String(Character.toChars(Integer.parseInt(e.substring(2), 16)));
                else if (e.startsWith("#")) r = new String(Character.toChars(Integer.parseInt(e.substring(1))));
                else switch (e) {
                    case "amp": r = "&"; break; case "lt": r = "<"; break; case "gt": r = ">"; break; case "quot": r = "\""; break; case "apos": r = "'"; break;
                    case "nbsp": r = "\u00a0"; break; case "mdash": r = "—"; break; case "ndash": r = "–"; break; case "hellip": r = "…"; break;
                    case "laquo": r = "«"; break; case "raquo": r = "»"; break; case "rsquo": r = "’"; break; case "lsquo": r = "‘"; break;
                    case "ldquo": r = "“"; break; case "rdquo": r = "”"; break;
                    default: r = m.group(0);
                }
            } catch (RuntimeException ex) { r = m.group(0); }
            m.appendReplacement(o, Matcher.quoteReplacement(r));
        }
        m.appendTail(o);
        return o.toString();
    }

    // ================= generated chapters =================
    private static File gen(File cacheDir) throws IOException {
        if (cacheDir == null) throw new IOException("Sin carpeta de trabajo");
        File d = new File(cacheDir, "g");
        File[] old = d.listFiles();
        if (old != null) for (File x : old) x.delete();
        d.mkdirs();
        return d;
    }

    static final String SHELL_HEAD = "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\"></head><body>";

    private static void writeChapter(Book b, File dir, int idx, String title, String body) throws IOException {
        String name = "c" + idx + ".html";
        byte[] data = (SHELL_HEAD + body + "</body></html>").getBytes(StandardCharsets.UTF_8);
        try (OutputStream o = new FileOutputStream(new File(dir, name))) { o.write(data); }
        Book.Chap c = new Book.Chap("g/" + name, data.length);
        c.title = title;
        b.chapters.add(c);
    }

    // ================= TXT =================
    static String decodeText(byte[] d) {
        int off = 0;
        if (d.length >= 3 && (d[0] & 0xFF) == 0xEF && (d[1] & 0xFF) == 0xBB && (d[2] & 0xFF) == 0xBF) return new String(d, 3, d.length - 3, StandardCharsets.UTF_8);
        if (d.length >= 2 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xFE) return new String(d, 2, d.length - 2, StandardCharsets.UTF_16LE);
        if (d.length >= 2 && (d[0] & 0xFF) == 0xFE && (d[1] & 0xFF) == 0xFF) return new String(d, 2, d.length - 2, StandardCharsets.UTF_16BE);
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(d, off, d.length - off)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return new String(d, off, d.length - off, Charset.forName("windows-1252"));
        }
    }

    private static final Pattern CHAPTER_LINE = Pattern.compile("^\\s*(cap[ií]tulo|cap\\.|chapter|parte|part|libro|book|pr[oó]logo|ep[ií]logo|prologue|epilogue)\\b.{0,70}$", Pattern.CASE_INSENSITIVE);

    private static void txt(File f, Book b, File cache, boolean metaOnly) throws IOException {
        if (metaOnly) return;
        if (f.length() > 60L << 20) throw new IOException("El archivo de texto es demasiado grande");
        String all = decodeText(readAll(new FileInputStream(f), 64 << 20)).replace("\r\n", "\n").replace('\r', '\n');
        File dir = gen(cache);
        String[] lines = all.split("\n", -1);
        int nonEmpty = 0, paras = 0;
        boolean prev = false;
        for (String l : lines) { boolean e = !l.trim().isEmpty(); if (e) nonEmpty++; if (e && !prev) paras++; prev = e; }
        boolean wrapped = paras > 0 && nonEmpty > 3 * paras;
        List<String> headings = new ArrayList<>();
        List<Integer> hline = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (CHAPTER_LINE.matcher(l).matches() && (i == 0 || lines[i - 1].trim().isEmpty()) && (i + 1 >= lines.length || lines[i + 1].trim().isEmpty() || !wrapped)) { headings.add(l.trim()); hline.add(i); }
        }
        boolean byHeading = headings.size() >= 2;
        StringBuilder body = new StringBuilder();
        StringBuilder par = new StringBuilder();
        String curTitle = "";
        int idx = 0, hi = 0;
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (byHeading && hi < hline.size() && hline.get(hi) == i) {
                flushPar(body, par);
                if (body.length() > 0 || idx > 0) { writeChapter(b, dir, idx++, curTitle, body.toString()); body.setLength(0); }
                curTitle = headings.get(hi++);
                body.append("<h2>").append(esc(curTitle)).append("</h2>");
                continue;
            }
            if (l.trim().isEmpty()) flushPar(body, par);
            else if (wrapped) { if (par.length() > 0) par.append(' '); par.append(l.trim()); }
            else { par.append(l.replaceAll("^\\s+", "")); flushPar(body, par); }
            if (!byHeading && body.length() > 50000 && par.length() == 0) {
                writeChapter(b, dir, idx, "Parte " + (idx + 1), body.toString());
                idx++; body.setLength(0);
            }
        }
        flushPar(body, par);
        if (body.length() > 0 || idx == 0) writeChapter(b, dir, idx++, byHeading ? curTitle : (idx == 0 ? b.title : "Parte " + (idx + 1)), body.toString());
        b.genDir = dir;
        if (b.chapters.size() > 1) for (int i = 0; i < b.chapters.size(); i++) b.toc.add(new Book.Toc(b.chapters.get(i).title.isEmpty() ? "Inicio" : b.chapters.get(i).title, i, "", 0));
    }

    private static void flushPar(StringBuilder body, StringBuilder par) {
        if (par.length() == 0) return;
        body.append("<p>").append(esc(par.toString())).append("</p>");
        par.setLength(0);
    }

    // ================= HTML =================
    private static void html(File f, Book b) throws IOException {
        byte[] d = readAll(new FileInputStream(f), 40 << 20);
        String s = decodeText(d);
        Matcher t = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(s);
        if (t.find()) { String x = clean(t.group(1)); if (!x.isEmpty()) b.title = x; }
        Matcher a = Pattern.compile("<meta[^>]+name=[\"']author[\"'][^>]*content=[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE).matcher(s);
        if (a.find()) b.author = unescape(a.group(1));
        b.sideDir = f.getParentFile();
        Book.Chap c = new Book.Chap("d/" + f.getName(), Math.max(1, f.length()));
        c.title = b.title;
        b.chapters.add(c);
    }

    // ================= RTF =================
    private static void rtf(File f, Book b, File cache, boolean metaOnly) throws IOException {
        if (f.length() > 40L << 20) throw new IOException("El archivo RTF es demasiado grande");
        String src = new String(readAll(new FileInputStream(f), 41 << 20), StandardCharsets.ISO_8859_1);
        if (!src.startsWith("{\\rtf")) throw new IOException("No es un RTF válido");
        Rtf r = new Rtf(src);
        r.run();
        if (!r.title.isEmpty()) b.title = r.title;
        b.author = r.author;
        if (metaOnly) return;
        File dir = gen(cache);
        List<String> paras = r.paragraphs;
        StringBuilder body = new StringBuilder();
        int idx = 0;
        for (String p : paras) {
            body.append(p);
            if (body.length() > 60000) { writeChapter(b, dir, idx, "Parte " + (idx + 1), body.toString()); idx++; body.setLength(0); }
        }
        if (body.length() > 0 || idx == 0) writeChapter(b, dir, idx, idx == 0 ? b.title : "Parte " + (idx + 1), body.toString());
        b.genDir = dir;
        if (b.chapters.size() > 1) for (int i = 0; i < b.chapters.size(); i++) b.toc.add(new Book.Toc(b.chapters.get(i).title, i, "", 0));
    }

    /** Small RTF reader: text, bold, italic, underline, alignment, accents and unicode. Pictures and tables are skipped. */
    static final class Rtf {
        final String s;
        int i;
        final List<String> paragraphs = new ArrayList<>();
        String title = "", author = "";
        private final StringBuilder para = new StringBuilder();
        private Charset cs = Charset.forName("windows-1252");
        private String align = "";
        private boolean paraHasText;

        Rtf(String s) { this.s = s; }

        private static final class St { boolean b, it, ul, skip; int uc = 1; String dest = ""; }

        private boolean fb, fi, fu; // open tags

        void run() {
            Deque<St> stack = new ArrayDeque<>();
            St cur = new St();
            StringBuilder info = null;
            int infoDepth = -1;
            StringBuilder dest = null;
            String destName = "";
            int destDepth = -1;
            int n = s.length();
            while (i < n) {
                char c = s.charAt(i++);
                if (c == '{') {
                    stack.push(cur);
                    St nx = new St();
                    nx.b = cur.b; nx.it = cur.it; nx.ul = cur.ul; nx.skip = cur.skip; nx.uc = cur.uc;
                    cur = nx;
                    if (i < n && s.charAt(i) == '\\' && i + 1 < n && s.charAt(i + 1) == '*') cur.skip = true;
                } else if (c == '}') {
                    if (destDepth == stack.size()) {
                        String v = dest.toString().trim();
                        if (destName.equals("title")) title = v; else if (destName.equals("author")) author = v;
                        dest = null; destDepth = -1;
                    }
                    if (!stack.isEmpty()) cur = stack.pop();
                } else if (c == '\\') {
                    if (i >= n) break;
                    char d = s.charAt(i);
                    if (d == '\\' || d == '{' || d == '}') { i++; out(cur, String.valueOf(d), dest); }
                    else if (d == '\'') {
                        if (i + 2 < n) {
                            try { int v = Integer.parseInt(s.substring(i + 1, i + 3), 16); i += 3; out(cur, new String(new byte[]{(byte) v}, cs), dest); } catch (NumberFormatException e) { i++; }
                        } else i = n;
                    } else if (d == '~') { i++; out(cur, "\u00a0", dest); }
                    else if (d == '_') { i++; out(cur, "‑", dest); }
                    else if (d == '-') { i++; }
                    else if (d == '*') { i++; cur.skip = true; }
                    else if (d == '\n' || d == '\r') { i++; endPara(); }
                    else if (Character.isLetter(d)) {
                        int st = i;
                        while (i < n && Character.isLetter(s.charAt(i))) i++;
                        String w = s.substring(st, i);
                        int num = Integer.MIN_VALUE;
                        int ns = i;
                        if (i < n && (s.charAt(i) == '-' || Character.isDigit(s.charAt(i)))) {
                            i++;
                            while (i < n && Character.isDigit(s.charAt(i))) i++;
                            try { num = Integer.parseInt(s.substring(ns, i)); } catch (NumberFormatException e) { num = 0; }
                        }
                        if (i < n && s.charAt(i) == ' ') i++;
                        switch (w) {
                            case "par": case "sect": endPara(); break;
                            case "line": para.append("<br>"); break;
                            case "tab": out(cur, "\u2003", dest); break;
                            case "b": cur.b = num != 0; break;
                            case "i": cur.it = num != 0; break;
                            case "ul": cur.ul = num != 0; break;
                            case "ulnone": cur.ul = false; break;
                            case "pard": align = ""; break;
                            case "qc": align = "center"; break;
                            case "qr": align = "right"; break;
                            case "qj": align = "justify"; break;
                            case "uc": if (num >= 0) cur.uc = num; break;
                            case "ansicpg": try { cs = Charset.forName("windows-" + num); } catch (Exception e) { } break;
                            case "u": {
                                int cp = num < 0 ? num + 65536 : num;
                                out(cur, new String(Character.toChars(cp & 0xFFFF)), dest);
                                for (int k = 0; k < cur.uc && i < n; k++) {
                                    if (s.charAt(i) == '\\' && i + 1 < n && s.charAt(i + 1) == '\'') i += 4; else if (s.charAt(i) != '{' && s.charAt(i) != '}') i++;
                                }
                                break;
                            }
                            case "fonttbl": case "colortbl": case "stylesheet": case "pict": case "header": case "footer": case "headerl": case "headerr": case "footerl": case "footerr":
                            case "footnote": case "object": case "generator": case "listtable": case "listoverridetable": case "rsidtbl": case "themedata": case "colorschememapping": case "datastore": case "latentstyles": case "fldinst": case "bkmkstart": case "bkmkend":
                                cur.skip = true; break;
                            case "info": break;
                            case "title": case "author":
                                if (dest == null) { dest = new StringBuilder(); destName = w; destDepth = stack.size(); }
                                break;
                            default: break;
                        }
                    } else i++;
                } else if (c == '\r' || c == '\n') {
                    // ignored in RTF
                } else {
                    out(cur, String.valueOf(c), dest);
                }
            }
            endPara();
        }

        private void out(St st, String t, StringBuilder dest) {
            if (dest != null) { dest.append(t); return; }
            if (st.skip) return;
            if (t.trim().isEmpty() && !paraHasText && !t.equals("\u2003")) { if (!t.isEmpty() && t.charAt(0) == ' ') return; }
            paraHasText = true;
            if (st.b != fb) { para.append(st.b ? "<b>" : "</b>"); fb = st.b; }
            if (st.it != fi) { para.append(st.it ? "<i>" : "</i>"); fi = st.it; }
            if (st.ul != fu) { para.append(st.ul ? "<u>" : "</u>"); fu = st.ul; }
            para.append(esc(t));
        }

        private void endPara() {
            if (fu) { para.append("</u>"); fu = false; }
            if (fi) { para.append("</i>"); fi = false; }
            if (fb) { para.append("</b>"); fb = false; }
            if (paraHasText) paragraphs.add("<p" + (align.isEmpty() ? "" : " style=\"text-align:" + align + "\"") + ">" + para + "</p>");
            para.setLength(0);
            paraHasText = false;
        }
    }

    // ================= DOCX =================
    private static void docx(File f, Book b, File cache, boolean metaOnly) throws IOException {
        try (ZipFile z = new ZipFile(f)) {
            String core = text(z, "docProps/core.xml", 1 << 20);
            if (core != null) {
                Matcher t = Pattern.compile("<dc:title[^>]*>(.*?)</dc:title>", Pattern.DOTALL).matcher(core);
                if (t.find() && !clean(t.group(1)).isEmpty()) b.title = clean(t.group(1));
                Matcher a = Pattern.compile("<dc:creator[^>]*>(.*?)</dc:creator>", Pattern.DOTALL).matcher(core);
                if (a.find()) b.author = clean(a.group(1));
            }
            if (metaOnly) { if (entry(z, "word/document.xml") == null) throw new IOException("No es un DOCX válido"); return; }
            ZipEntry doc = entry(z, "word/document.xml");
            if (doc == null) throw new IOException("No es un DOCX válido");
            // styles: id -> name
            final Map<String, String> styles = new HashMap<>();
            String st = text(z, "word/styles.xml", 8 << 20);
            if (st != null) {
                Matcher m = Pattern.compile("<w:style\\b[^>]*w:styleId=\"([^\"]+)\"[^>]*>.*?<w:name w:val=\"([^\"]+)\"", Pattern.DOTALL).matcher(st);
                while (m.find()) styles.put(m.group(1), m.group(2));
            }
            final Map<String, String> rels = new HashMap<>();
            String rl = text(z, "word/_rels/document.xml.rels", 2 << 20);
            if (rl != null) {
                Matcher m = Pattern.compile("<Relationship\\b([^>]*)/?>").matcher(rl);
                while (m.find()) {
                    String a = m.group(1);
                    String id = attr(a, "Id"), tg = attr(a, "Target");
                    if (id == null || tg == null) continue;
                    boolean ext = "External".equals(attr(a, "TargetMode"));
                    rels.put(id, ext ? tg : "z/" + norm("word/", tg));
                }
            }
            DocxHandler h = new DocxHandler(styles, rels);
            sax(z.getInputStream(doc), h);
            h.finish();
            File dir = gen(cache);
            int idx = 0;
            // split at the top heading level present (1 or 2)
            int split = h.minLevel <= 1 ? 1 : h.minLevel == 2 ? 2 : 0;
            StringBuilder body = new StringBuilder();
            String title = b.title;
            List<Object[]> tocs = new ArrayList<>();
            for (DocxHandler.Block bl : h.blocks) {
                boolean cut = split > 0 && bl.level > 0 && bl.level <= split && body.length() > 0;
                if (!cut && body.length() > 120000 && bl.level == 0) cut = true;
                if (cut) { writeChapter(b, dir, idx++, title, body.toString()); body.setLength(0); }
                if (bl.level > 0 && bl.level <= split && (body.length() == 0)) title = bl.text;
                if (bl.level > 0 && bl.level <= 3) tocs.add(new Object[]{bl.text, b.chapters.size(), bl.id, bl.level - 1});
                body.append(bl.html);
            }
            if (body.length() > 0 || idx == 0) writeChapter(b, dir, idx, title, body.toString());
            b.genDir = dir;
            b.zip = new ZipFile(f);
            for (Object[] t : tocs) b.toc.add(new Book.Toc((String) t[0], Math.min((Integer) t[1], b.chapters.size() - 1), (String) t[2], (Integer) t[3]));
            if (b.toc.isEmpty() && b.chapters.size() > 1) for (int i = 0; i < b.chapters.size(); i++) b.toc.add(new Book.Toc(b.chapters.get(i).title, i, "", 0));
        }
    }

    static String attr(String attrs, String name) {
        Matcher m = Pattern.compile("\\b" + name + "\\s*=\\s*\"([^\"]*)\"").matcher(attrs);
        return m.find() ? m.group(1) : null;
    }

    private static final class DocxHandler extends DefaultHandler {
        static final class Block { String html, text, id = ""; int level; }
        final List<Block> blocks = new ArrayList<>();
        final Map<String, String> styles, rels;
        int minLevel = 99, counter;
        // paragraph state
        StringBuilder p = new StringBuilder(), plain = new StringBuilder();
        String pStyle = "", jc = "";
        boolean inP, inT, bold, ital, under, strike, sup, sub, list, inRunProps, inParaProps;
        int ilvl;
        boolean openB, openI, openU, openS, openSup, openSub;
        String link = null;
        // tables
        int tableDepth;
        StringBuilder table = new StringBuilder();
        boolean cellOpen, rowOpen;

        DocxHandler(Map<String, String> styles, Map<String, String> rels) { this.styles = styles; this.rels = rels; }

        void finish() { }

        int headingLevel(String style) {
            String name = styles.containsKey(style) ? styles.get(style) : style;
            String l = name.toLowerCase(Locale.ROOT).replace("í", "i");
            Matcher m = Pattern.compile("^(heading|titulo|título|ttulo)\\s*(\\d)").matcher(l);
            if (m.find()) return Integer.parseInt(m.group(2));
            if (l.equals("title") || l.equals("titulo")) return 1;
            return 0;
        }

        @Override public void startElement(String u, String l, String q, Attributes a) {
            switch (q) {
                case "w:p": inP = true; p.setLength(0); plain.setLength(0); pStyle = ""; jc = ""; list = false; ilvl = 0; openB = openI = openU = openS = openSup = openSub = false; break;
                case "w:pPr": inParaProps = true; break;
                case "w:pStyle": if (inP) pStyle = a.getValue("w:val") == null ? "" : a.getValue("w:val"); break;
                case "w:jc": if (inParaProps) jc = a.getValue("w:val") == null ? "" : a.getValue("w:val"); break;
                case "w:numPr": if (inP) list = true; break;
                case "w:ilvl": if (inP) try { ilvl = Integer.parseInt(a.getValue("w:val")); } catch (Exception ignored) { } break;
                case "w:r": bold = ital = under = strike = sup = sub = false; break;
                case "w:rPr": inRunProps = true; break;
                case "w:b": if (inRunProps) bold = !"0".equals(a.getValue("w:val")) && !"false".equals(a.getValue("w:val")); break;
                case "w:i": if (inRunProps) ital = !"0".equals(a.getValue("w:val")) && !"false".equals(a.getValue("w:val")); break;
                case "w:u": if (inRunProps) under = !"none".equals(a.getValue("w:val")); break;
                case "w:strike": if (inRunProps) strike = true; break;
                case "w:vertAlign": if (inRunProps) { sup = "superscript".equals(a.getValue("w:val")); sub = "subscript".equals(a.getValue("w:val")); } break;
                case "w:t": inT = true; break;
                case "w:tab": if (inP && !inRunProps && !inParaProps) { fmt(); p.append("\u2003"); plain.append(' '); } break;
                case "w:br": if (inP) { String t = a.getValue("w:type"); if (t == null || t.equals("textWrapping")) { p.append("<br>"); plain.append(' '); } } break;
                case "w:hyperlink": {
                    String id = a.getValue("r:id");
                    if (id != null && rels.containsKey(id) && rels.get(id).startsWith("http")) { closeFmt(); link = rels.get(id); p.append("<a href=\"").append(esc(link)).append("\">"); }
                    break;
                }
                case "a:blip": case "v:imagedata": {
                    String id = a.getValue("r:embed") != null ? a.getValue("r:embed") : a.getValue("r:id");
                    if (id != null && rels.containsKey(id) && inP) { closeFmt(); p.append("<img src=\"/").append(esc(rels.get(id))).append("\" alt=\"\">"); }
                    break;
                }
                case "w:tbl": tableDepth++; if (tableDepth == 1) table.setLength(0); table.append("<table border=\"1\" style=\"border-collapse:collapse;width:100%\">"); break;
                case "w:tr": table.append("<tr>"); break;
                case "w:tc": table.append("<td>"); cellOpen = true; break;
                default: break;
            }
        }

        private void fmt() {
            if (bold != openB) { p.append(bold ? "<b>" : "</b>"); openB = bold; }
            if (ital != openI) { p.append(ital ? "<i>" : "</i>"); openI = ital; }
            if (under != openU) { p.append(under ? "<u>" : "</u>"); openU = under; }
            if (strike != openS) { p.append(strike ? "<s>" : "</s>"); openS = strike; }
            if (sup != openSup) { p.append(sup ? "<sup>" : "</sup>"); openSup = sup; }
            if (sub != openSub) { p.append(sub ? "<sub>" : "</sub>"); openSub = sub; }
        }

        private void closeFmt() {
            if (openSub) { p.append("</sub>"); openSub = false; }
            if (openSup) { p.append("</sup>"); openSup = false; }
            if (openS) { p.append("</s>"); openS = false; }
            if (openU) { p.append("</u>"); openU = false; }
            if (openI) { p.append("</i>"); openI = false; }
            if (openB) { p.append("</b>"); openB = false; }
        }

        @Override public void characters(char[] c, int s, int len) {
            if (inT && inP) { fmt(); String t = new String(c, s, len); p.append(esc(t)); plain.append(t); }
        }

        @Override public void endElement(String u, String l, String q) {
            switch (q) {
                case "w:t": inT = false; break;
                case "w:rPr": inRunProps = false; break;
                case "w:pPr": inParaProps = false; break;
                case "w:hyperlink": if (link != null) { closeFmt(); p.append("</a>"); link = null; } break;
                case "w:p": {
                    closeFmt();
                    inP = false;
                    int lv = headingLevel(pStyle);
                    String text = plain.toString().trim();
                    String html;
                    String id = "";
                    boolean hasImg = p.indexOf("<img") >= 0;
                    if (text.isEmpty() && !hasImg) { if (tableDepth == 0) break; html = ""; }
                    else if (lv > 0 && !text.isEmpty()) {
                        id = "h" + (counter++);
                        int hl = Math.min(6, lv + 0);
                        html = "<h" + hl + " id=\"" + id + "\">" + p + "</h" + hl + ">";
                        minLevel = Math.min(minLevel, lv);
                    } else if (list) html = "<p style=\"margin-left:" + (1.2 + ilvl * 1.2) + "em;text-indent:-0.9em\">• " + p + "</p>";
                    else html = "<p" + (jc.equals("center") ? " style=\"text-align:center\"" : jc.equals("right") ? " style=\"text-align:right\"" : jc.equals("both") ? " style=\"text-align:justify\"" : "") + ">" + p + "</p>";
                    if (tableDepth > 0) { table.append(html); break; }
                    Block b = new Block();
                    b.html = html; b.text = text; b.level = (lv > 0 && !text.isEmpty()) ? lv : 0; b.id = id;
                    blocks.add(b);
                    break;
                }
                case "w:tc": table.append("</td>"); cellOpen = false; break;
                case "w:tr": table.append("</tr>"); break;
                case "w:tbl": {
                    table.append("</table>");
                    tableDepth--;
                    if (tableDepth == 0) { Block b = new Block(); b.html = table.toString(); b.text = ""; b.level = 0; blocks.add(b); }
                    break;
                }
                default: break;
            }
        }
    }

    // ================= search =================
    /** Plain text of an HTML chapter in the same order the browser would see it (no tags, scripts or styles). */
    static String plainText(String html) {
        String s = html.replaceAll("(?is)<head\\b.*?</head>", "").replaceAll("(?is)<script\\b.*?</script>", "").replaceAll("(?is)<style\\b.*?</style>", "").replaceAll("(?s)<!--.*?-->", "");
        s = s.replaceAll("(?s)<[^>]*>", "");
        return unescape(s);
    }

    static Pattern searchPattern(String q) {
        StringBuilder sb = new StringBuilder();
        for (String w : q.trim().split("\\s+")) { if (sb.length() > 0) sb.append("\\s+"); sb.append(Pattern.quote(w)); }
        return Pattern.compile(sb.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }
}
