package apkforge.core;

import com.android.tools.smali.baksmali.Baksmali;
import com.android.tools.smali.baksmali.BaksmaliOptions;
import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.smali.Smali;
import com.android.tools.smali.smali.SmaliOptions;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;

/**
 * An editable, decompiled APK.
 *
 * Layout of a project folder:
 *   original.apk          copy of the input APK (untouched)
 *   smali/classes/...     disassembled code of classes.dex (classes2.dex -> smali/classes2, ...)
 *   files/...             every other file of the APK (assets, lib/, res/ raw files, ...)
 *   apkforge.properties   bookkeeping
 *
 * Binary resources (AndroidManifest.xml, res/*.xml, resources.arsc) are kept in their
 * compiled form: they can be replaced but are not decoded to text.
 */
public final class ApkProject {
    public interface Log { void log(String msg); }

    public static final String ORIGINAL = "original.apk";
    public static final String SMALI = "smali";
    public static final String FILES = "files";
    public static final String META = "apkforge.properties";

    private static final Pattern DEX = Pattern.compile("classes\\d*\\.dex");
    private static final long FIXED_TIME = 1230768000000L; // 2009-01-01, reproducible zips

    public final File dir;
    private final Properties props = new Properties();

    private ApkProject(File dir) throws IOException {
        this.dir = dir;
        File m = new File(dir, META);
        if (m.exists()) try (InputStream in = new FileInputStream(m)) { props.load(in); }
    }

    public static ApkProject open(File dir) throws IOException {
        if (!new File(dir, ORIGINAL).isFile()) throw new IOException("Not an apkforge project: " + dir);
        return new ApkProject(dir);
    }

    public String get(String key) { return props.getProperty(key); }

    // ------------------------------------------------------------------ decompile
    public static ApkProject decompile(File apk, File dir, Log log) throws Exception {
        deleteTree(dir);
        if (!dir.mkdirs()) throw new IOException("Cannot create " + dir);
        ApkProject p = new ApkProject(dir);
        File orig = new File(dir, ORIGINAL);
        copy(apk, orig);
        File filesDir = new File(dir, FILES);
        filesDir.mkdirs();

        try (ZipFile zip = new ZipFile(orig)) {
            for (ZipEntry e : Collections.list(zip.entries())) {
                if (e.isDirectory() || isSignatureFile(e.getName())) continue;
                String name = safeName(e.getName());
                if (DEX.matcher(name).matches()) {
                    String base = name.substring(0, name.length() - 4);
                    File tmp = File.createTempFile("apkforge", ".dex", dir);
                    try {
                        try (InputStream in = zip.getInputStream(e)) { writeFile(tmp, in); }
                        int api = apiForDex(tmp);
                        p.props.setProperty("api." + base, Integer.toString(api));
                        log.log("Disassembling " + name + " (dex api " + api + ")...");
                        DexBackedDexFile dex = DexFileFactory.loadDexFile(tmp, Opcodes.forApi(api));
                        BaksmaliOptions bo = new BaksmaliOptions();
                        bo.apiLevel = api;
                        File out = new File(new File(dir, SMALI), base);
                        out.mkdirs();
                        if (!Baksmali.disassembleDexFile(dex, out, jobs(), bo))
                            throw new IOException("baksmali failed on " + name);
                    } finally {
                        tmp.delete();
                    }
                } else {
                    try (InputStream in = zip.getInputStream(e)) {
                        writeFile(new File(filesDir, name), in);
                    }
                }
            }
        }
        String signer = Signing.signerSha256(orig);
        if (signer != null) p.props.setProperty("originalSigner", signer);
        p.props.setProperty("sourceName", apk.getName());
        // Everything written so far is "unmodified"; edits made later have a newer mtime.
        Thread.sleep(1100);
        p.props.setProperty("decompiledAt", Long.toString(System.currentTimeMillis()));
        p.save();
        log.log("Decompiled to " + dir);
        return p;
    }

    // ------------------------------------------------------------------ build
    /** Rebuilds the project into an UNSIGNED, aligned APK. */
    public void build(File outApk, Log log) throws Exception {
        long since = Long.parseLong(props.getProperty("decompiledAt", "0"));
        File filesDir = new File(dir, FILES);
        File smaliDir = new File(dir, SMALI);
        Set<String> written = new HashSet<>();

        try (ZipFile zip = new ZipFile(new File(dir, ORIGINAL));
             CountingOutputStream cos = new CountingOutputStream(
                     new BufferedOutputStream(new FileOutputStream(outApk), 1 << 16));
             ZipOutputStream zos = new ZipOutputStream(cos)) {

            for (ZipEntry e : Collections.list(zip.entries())) {
                String name = e.getName();
                if (e.isDirectory() || isSignatureFile(name) || !written.add(name)) continue;
                byte[] data;
                if (DEX.matcher(name).matches()) {
                    String base = name.substring(0, name.length() - 4);
                    File sd = new File(smaliDir, base);
                    if (sd.isDirectory() && newerThan(sd, since)) {
                        data = assemble(sd, apiFor(base), log);
                    } else {
                        data = readAll(zip, e);
                    }
                } else {
                    File f = new File(filesDir, name);
                    if (!f.isFile()) { log.log("Removed: " + name); continue; }
                    data = f.lastModified() > since ? readFile(f) : readAll(zip, e);
                    if (f.lastModified() > since) log.log("Changed: " + name);
                }
                put(zos, cos, name, data, e.getMethod());
            }

            // New smali folders (e.g. you added smali/classes3) and new files.
            File[] dexDirs = smaliDir.listFiles(File::isDirectory);
            if (dexDirs != null) for (File sd : dexDirs) {
                String name = sd.getName() + ".dex";
                if (written.add(name)) put(zos, cos, name, assemble(sd, apiFor(sd.getName()), log), ZipEntry.DEFLATED);
            }
            for (File f : listFiles(filesDir)) {
                String name = relative(filesDir, f);
                if (written.add(name)) {
                    log.log("Added: " + name);
                    boolean store = name.endsWith(".so") || name.equals("resources.arsc");
                    put(zos, cos, name, readFile(f), store ? ZipEntry.STORED : ZipEntry.DEFLATED);
                }
            }
        }
        log.log("Built " + outApk.getName() + " (" + outApk.length() / 1024 + " KB, unsigned)");
    }

    private int apiFor(String base) {
        return Integer.parseInt(props.getProperty("api." + base, props.getProperty("api.classes", "15")));
    }

    private static byte[] assemble(File smaliDir, int api, Log log) throws Exception {
        log.log("Assembling " + smaliDir.getName() + ".dex from smali...");
        File tmp = File.createTempFile("apkforge", ".dex", smaliDir.getParentFile());
        try {
            SmaliOptions o = new SmaliOptions();
            o.apiLevel = api;
            o.jobs = jobs();
            o.outputDexFile = tmp.getAbsolutePath();
            o.verboseErrors = true;
            if (!Smali.assemble(o, Collections.singletonList(smaliDir.getAbsolutePath())))
                throw new IOException("smali errors in " + smaliDir.getName() + " (see log above)");
            return readFile(tmp);
        } finally {
            tmp.delete();
        }
    }

    /** Writes a zip entry; STORED entries are aligned (4 bytes, 16 KB for .so) like zipalign. */
    private static void put(ZipOutputStream zos, CountingOutputStream cos, String name, byte[] data, int method)
            throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(FIXED_TIME);
        if (method == ZipEntry.STORED) {
            CRC32 crc = new CRC32();
            crc.update(data);
            e.setMethod(ZipEntry.STORED);
            e.setSize(data.length);
            e.setCompressedSize(data.length);
            e.setCrc(crc.getValue());
            int align = name.endsWith(".so") ? 16384 : 4;
            long dataStart = cos.count + 30 + name.getBytes(StandardCharsets.UTF_8).length;
            int pad = (int) ((align - dataStart % align) % align);
            while (pad < 6) pad += align;
            // Android zipalign extra field 0xD935: [id][len][alignment][zeros...]
            byte[] extra = new byte[pad];
            extra[0] = 0x35; extra[1] = (byte) 0xD9;
            extra[2] = (byte) (pad - 4); extra[3] = (byte) ((pad - 4) >> 8);
            extra[4] = (byte) align; extra[5] = (byte) (align >> 8);
            e.setExtra(extra);
        } else {
            e.setMethod(ZipEntry.DEFLATED);
        }
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    // ------------------------------------------------------------------ export / import (for AI editing)
    /** Zip the whole project folder (smali/, files/, original.apk, apkforge.json) to a stream. */
    public void exportZip(OutputStream rawOut, Log log) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(rawOut))) {
            for (File f : listFiles(dir)) {
                String name = dir.toURI().relativize(f.toURI()).getPath();
                ZipEntry e = new ZipEntry(name);
                e.setTime(f.lastModified());
                zos.putNextEntry(e);
                try (InputStream in = new FileInputStream(f)) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
                }
                zos.closeEntry();
            }
        }
        if (log != null) log.log("Exported project zip.");
    }

    /**
     * Unzip an edited project zip into destDir and open it. The zip must contain a project
     * (an original.apk). Everything is then treated as edited, so the rebuild uses the folder.
     */
    public static ApkProject importZip(InputStream rawIn, File destDir, Log log) throws Exception {
        deleteTree(destDir);
        destDir.mkdirs();
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(rawIn))) {
            ZipEntry e;
            byte[] buf = new byte[1 << 16];
            while ((e = zis.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String name = safeName(e.getName());
                // tolerate a single top-level folder wrapping the project
                File out = new File(destDir, name);
                out.getParentFile().mkdirs();
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = zis.read(buf)) > 0) os.write(buf, 0, n);
                }
            }
        }
        // if the project sits one folder deep (zip of a folder), lift it up
        if (!new File(destDir, ORIGINAL).isFile()) {
            File[] kids = destDir.listFiles(File::isDirectory);
            if (kids != null) for (File k : kids) {
                if (new File(k, ORIGINAL).isFile()) {
                    for (File child : k.listFiles()) child.renameTo(new File(destDir, child.getName()));
                    break;
                }
            }
        }
        if (!new File(destDir, ORIGINAL).isFile())
            throw new IOException("This zip is not an APK Forge project (no original.apk inside). "
                    + "Export it first, edit the files inside, then zip and import the same folder.");
        ApkProject p = new ApkProject(destDir);
        // Treat all extracted files as edits, so the rebuild uses the imported folder.
        p.props.setProperty("decompiledAt", "0");
        p.save();
        if (log != null) log.log("Imported edited project. Ready to build.");
        return p;
    }

    // ------------------------------------------------------------------ helpers
    private void save() throws IOException {
        try (OutputStream out = new FileOutputStream(new File(dir, META))) { props.store(out, "apkforge"); }
    }

    static boolean isSignatureFile(String name) {
        String n = name.toUpperCase(Locale.ROOT);
        if (!n.startsWith("META-INF/") || n.indexOf('/', 9) >= 0) return false;
        return n.equals("META-INF/MANIFEST.MF") || n.endsWith(".SF") || n.endsWith(".RSA")
                || n.endsWith(".DSA") || n.endsWith(".EC");
    }

    /** Rejects zip-slip paths like ../../x */
    private static String safeName(String name) throws IOException {
        String n = name.replace('\\', '/');
        if (n.startsWith("/") || n.contains("../") || n.equals("..") || n.contains(":"))
            throw new IOException("Unsafe path in APK: " + name);
        return n;
    }

    /** API level matching the dex file's version, so we write the same format back. */
    private static int apiForDex(File dex) throws IOException {
        byte[] h = new byte[8];
        try (InputStream in = new FileInputStream(dex)) {
            if (in.read(h) != 8) throw new IOException("bad dex");
        }
        String v = new String(h, 4, 3, StandardCharsets.US_ASCII);
        switch (v) {
            case "035": return 15;
            case "037": return 24;
            case "038": return 26;
            case "039": return 28;
            default: return 28;
        }
    }

    private static boolean newerThan(File f, long t) {
        if (f.isFile()) return f.lastModified() > t;
        File[] kids = f.listFiles();
        if (kids == null) return false;
        if (f.lastModified() > t) return true; // a file was added or deleted
        for (File k : kids) if (newerThan(k, t)) return true;
        return false;
    }

    public static List<File> listFiles(File root) {
        List<File> out = new ArrayList<>();
        Deque<File> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            File[] kids = stack.pop().listFiles();
            if (kids == null) continue;
            Arrays.sort(kids);
            for (File k : kids) { if (k.isDirectory()) stack.push(k); else out.add(k); }
        }
        return out;
    }

    private static String relative(File root, File f) {
        return root.toURI().relativize(f.toURI()).getPath();
    }

    static int jobs() { return Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors())); }

    public static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    static void copy(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from)) { writeFile(to, in); }
    }

    static void writeFile(File f, InputStream in) throws IOException {
        f.getParentFile().mkdirs();
        try (OutputStream out = new FileOutputStream(f)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    static byte[] readFile(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) { return readStream(in); }
    }

    private static byte[] readAll(ZipFile z, ZipEntry e) throws IOException {
        try (InputStream in = z.getInputStream(e)) { return readStream(in); }
    }

    private static byte[] readStream(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    static final class CountingOutputStream extends FilterOutputStream {
        long count;
        CountingOutputStream(OutputStream out) { super(out); }
        @Override public void write(int b) throws IOException { out.write(b); count++; }
        @Override public void write(byte[] b, int off, int len) throws IOException { out.write(b, off, len); count += len; }
    }
}
