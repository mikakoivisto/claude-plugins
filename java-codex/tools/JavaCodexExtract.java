import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.AnnotationMemberDeclaration;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.comments.JavadocComment;
import com.github.javaparser.javadoc.Javadoc;
import com.github.javaparser.javadoc.JavadocBlockTag;
import com.github.javaparser.javadoc.description.JavadocDescription;
import com.github.javaparser.javadoc.description.JavadocDescriptionElement;
import com.github.javaparser.javadoc.description.JavadocInlineTag;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Deterministic extractor: Maven sources JAR -> per-class Markdown API docs
 * in the java-codex cache format (Format 2).
 *
 * Usage:
 *   java JavaCodexExtract --jar <sources.jar> --out <artifact-dir> \
 *        --coords groupId:artifactId:version \
 *        [--packages prefix1,prefix2] [--note "manifest note"]
 *
 * Writes <artifact-dir>/classes/<FQCN>.md per public top-level type and
 * <artifact-dir>/manifest.md. Prints the artifact dir on stdout, stats on
 * stderr. Exit code 0 on success (even with per-file parse failures),
 * non-zero when nothing could be extracted.
 */
public final class JavaCodexExtract {

    // ---- placeholder segments protect code content from HTML processing ----
    private static final int SEG_CODE = 0; // from {@code}/{@link}/<code> — content final except nested expansion
    private static final int SEG_PRE = 1;  // from <pre> — strip tags + unescape at restore

    private record Seg(int kind, String content) {}

    private static final class PkgInfo {
        String description = "";
        boolean internal;
        final TreeMap<String, String> types = new TreeMap<>(); // simple name -> kind label
    }

    private static final Pattern COORDS_RE =
            Pattern.compile("[A-Za-z0-9._-]+:[A-Za-z0-9._-]+:[A-Za-z0-9._-]+");

    private final JavaParser parser;
    private int stubs;
    private int failures;
    private final List<String> failureNotes = new ArrayList<>();

    private JavaCodexExtract() {
        ParserConfiguration pc = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE);
        this.parser = new JavaParser(pc);
    }

    public static void main(String[] args) throws Exception {
        String jar = null, out = null, coords = null, note = null;
        List<String> pkgFilters = List.of();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--jar" -> jar = args[++i];
                case "--out" -> out = args[++i];
                case "--coords" -> coords = args[++i];
                case "--note" -> note = args[++i];
                case "--packages" -> pkgFilters = List.of(args[++i].split(","));
                default -> die("unknown argument: " + args[i]);
            }
        }
        if (jar == null || out == null || coords == null)
            die("required: --jar <sources.jar> --out <dir> --coords g:a:v");
        if (!COORDS_RE.matcher(coords).matches())
            die("malformed coordinates: " + coords);
        if (!Files.isRegularFile(Path.of(jar)))
            die("jar not found: " + jar);

        long t0 = System.nanoTime();
        JavaCodexExtract x = new JavaCodexExtract();
        int written = x.run(Path.of(jar), Path.of(out), coords, note, pkgFilters);
        long ms = (System.nanoTime() - t0) / 1_000_000;

        if (written == 0) die("no public types extracted from " + jar);
        System.err.printf("java-codex-extract: %d types (%d internal stubs, %d parse failures) in %dms%n",
                written, x.stubs, x.failures, ms);
        for (String f : x.failureNotes) System.err.println("  parse failure: " + f);
        System.out.println(out);
    }

    private static void die(String msg) {
        System.err.println("error: " + msg);
        System.exit(1);
    }

    private int run(Path jar, Path outDir, String coords, String note, List<String> pkgFilters)
            throws Exception {
        Path classesDir = outDir.resolve("classes");
        Files.createDirectories(classesDir);

        TreeMap<String, PkgInfo> packages = new TreeMap<>();
        int written = 0;

        try (ZipFile zf = new ZipFile(jar.toFile())) {
            TreeMap<String, ZipEntry> sources = new TreeMap<>();
            List<ZipEntry> packageInfos = new ArrayList<>();
            for (var en = zf.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (e.isDirectory() || !name.endsWith(".java")) continue;
                if (name.startsWith("META-INF/")) continue;
                if (name.endsWith("module-info.java")) continue;
                if (name.endsWith("package-info.java")) packageInfos.add(e);
                else sources.put(name, e);
            }

            Map<String, String> pkgDocs = new TreeMap<>();
            for (ZipEntry e : packageInfos) {
                try {
                    CompilationUnit cu = parse(read(zf, e));
                    String pkg = cu.getPackageDeclaration()
                            .map(pd -> pd.getNameAsString()).orElse("");
                    Optional<Javadoc> jd = cu.getPackageDeclaration()
                            .flatMap(pd -> pd.getComment())
                            .filter(c -> c instanceof JavadocComment)
                            .map(c -> ((JavadocComment) c).parse());
                    if (jd.isEmpty())
                        jd = cu.getComments().stream()
                                .filter(c -> c instanceof JavadocComment)
                                .map(c -> ((JavadocComment) c).parse())
                                .findFirst();
                    jd.ifPresent(doc ->
                            pkgDocs.put(pkg, firstSentence(cleanDescription(doc.getDescription()))));
                } catch (Exception ignored) {
                    // package docs are best-effort
                }
            }

            for (Map.Entry<String, ZipEntry> src : sources.entrySet()) {
                String path = src.getKey();
                String content = read(zf, src.getValue());
                CompilationUnit cu;
                try {
                    cu = parse(content);
                } catch (Exception ex) {
                    String fqcn = path.replace('/', '.').replaceAll("\\.java$", "");
                    if (!packageMatches(pkgOf(fqcn), pkgFilters)) continue;
                    failures++;
                    failureNotes.add(path);
                    writeDoc(classesDir, fqcn, "# " + fqcn + "\n\nSource could not be parsed."
                            + " Refer to the source JAR for this class.\n");
                    record(packages, pkgDocs, pkgOf(fqcn), simpleOf(fqcn), "unparsed");
                    written++;
                    continue;
                }
                String pkg = cu.getPackageDeclaration().map(pd -> pd.getNameAsString()).orElse("");
                if (!packageMatches(pkg, pkgFilters)) continue;
                boolean internal = isInternalPkg(pkg);
                for (TypeDeclaration<?> td : cu.getTypes()) {
                    if (!hasMod(td.getModifiers(), Modifier.Keyword.PUBLIC)) continue;
                    String fqcn = pkg.isEmpty() ? td.getNameAsString()
                            : pkg + "." + td.getNameAsString();
                    String doc;
                    if (internal) {
                        doc = "# " + fqcn + "\n\nInternal implementation class."
                                + " Not part of public API.\n";
                        stubs++;
                    } else {
                        doc = renderType(td, fqcn, pkg);
                    }
                    writeDoc(classesDir, fqcn, doc);
                    record(packages, pkgDocs, pkg, td.getNameAsString(), kindOf(td));
                    written++;
                }
            }
        }

        Files.writeString(outDir.resolve("manifest.md"),
                renderManifest(coords, jar, note, packages, written), StandardCharsets.UTF_8);
        return written;
    }

    private CompilationUnit parse(String content) {
        ParseResult<CompilationUnit> r = parser.parse(content);
        if (!r.isSuccessful() || r.getResult().isEmpty())
            throw new IllegalStateException("parse failed: "
                    + (r.getProblems().isEmpty() ? "unknown" : r.getProblems().get(0).toString()));
        return r.getResult().get();
    }

    private static String read(ZipFile zf, ZipEntry e) throws Exception {
        try (var in = zf.getInputStream(e)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void writeDoc(Path classesDir, String fqcn, String doc) throws Exception {
        Files.writeString(classesDir.resolve(fqcn + ".md"), doc, StandardCharsets.UTF_8);
    }

    private static void record(TreeMap<String, PkgInfo> packages, Map<String, String> pkgDocs,
                               String pkg, String simpleName, String kind) {
        PkgInfo pi = packages.computeIfAbsent(pkg, k -> new PkgInfo());
        pi.internal = isInternalPkg(pkg);
        pi.description = pkgDocs.getOrDefault(pkg, "");
        pi.types.put(simpleName, kind);
    }

    private static String pkgOf(String fqcn) {
        int i = fqcn.lastIndexOf('.');
        return i < 0 ? "" : fqcn.substring(0, i);
    }

    private static String simpleOf(String fqcn) {
        int i = fqcn.lastIndexOf('.');
        return i < 0 ? fqcn : fqcn.substring(i + 1);
    }

    private static boolean isInternalPkg(String pkg) {
        return pkg.contains(".impl.") || pkg.endsWith(".impl")
                || pkg.contains(".internal.") || pkg.endsWith(".internal");
    }

    private static boolean packageMatches(String pkg, List<String> filters) {
        if (filters.isEmpty()) return true;
        for (String f : filters) {
            String p = f.trim();
            if (p.isEmpty()) continue;
            if (pkg.equals(p) || pkg.startsWith(p + ".")) return true;
        }
        return false;
    }

    private static boolean hasMod(NodeList<Modifier> mods, Modifier.Keyword kw) {
        for (Modifier m : mods) if (m.getKeyword() == kw) return true;
        return false;
    }

    private static boolean memberIncluded(NodeList<Modifier> mods, boolean interfaceLike) {
        boolean pub = hasMod(mods, Modifier.Keyword.PUBLIC);
        boolean prot = hasMod(mods, Modifier.Keyword.PROTECTED);
        boolean priv = hasMod(mods, Modifier.Keyword.PRIVATE);
        if (pub || prot) return true;
        if (priv) return false;
        return interfaceLike; // interface/annotation members are implicitly public
    }

    private static String kindOf(TypeDeclaration<?> td) {
        if (td instanceof ClassOrInterfaceDeclaration c)
            return c.isInterface() ? "interface" : "class";
        if (td instanceof EnumDeclaration) return "enum";
        if (td instanceof RecordDeclaration) return "record";
        if (td instanceof AnnotationDeclaration) return "annotation";
        return "type";
    }

    private static boolean isInterfaceLike(TypeDeclaration<?> td) {
        return (td instanceof ClassOrInterfaceDeclaration c && c.isInterface())
                || td instanceof AnnotationDeclaration;
    }

    // ---------------------------------------------------------------- render

    private String renderType(TypeDeclaration<?> td, String fqcn, String pkg) {
        StringBuilder md = new StringBuilder();
        md.append("# ").append(fqcn).append("\n\n");
        md.append("- **Package**: `").append(pkg.isEmpty() ? "(default)" : pkg).append("`\n");

        String kind = kindOf(td);
        StringBuilder kindLine = new StringBuilder(kind);
        if (hasMod(td.getModifiers(), Modifier.Keyword.ABSTRACT) && !isInterfaceLike(td))
            kindLine.append(" (abstract)");
        else if (hasMod(td.getModifiers(), Modifier.Keyword.FINAL)) kindLine.append(" (final)");
        md.append("- **Type**: ").append(kindLine).append("\n");

        if (td instanceof ClassOrInterfaceDeclaration c) {
            if (!c.getTypeParameters().isEmpty())
                md.append("- **Type parameters**: `<").append(joinNodes(c.getTypeParameters()))
                        .append(">`\n");
            if (!c.getExtendedTypes().isEmpty())
                md.append("- **Extends**: ").append(backtickJoin(c.getExtendedTypes())).append("\n");
            if (!c.getImplementedTypes().isEmpty())
                md.append("- **Implements**: ").append(backtickJoin(c.getImplementedTypes()))
                        .append("\n");
        } else if (td instanceof EnumDeclaration e) {
            if (!e.getImplementedTypes().isEmpty())
                md.append("- **Implements**: ").append(backtickJoin(e.getImplementedTypes()))
                        .append("\n");
        } else if (td instanceof RecordDeclaration r) {
            if (!r.getTypeParameters().isEmpty())
                md.append("- **Type parameters**: `<").append(joinNodes(r.getTypeParameters()))
                        .append(">`\n");
            md.append("- **Components**: `(").append(joinNodes(r.getParameters())).append(")`\n");
            if (!r.getImplementedTypes().isEmpty())
                md.append("- **Implements**: ").append(backtickJoin(r.getImplementedTypes()))
                        .append("\n");
        }
        md.append("\n");

        Optional<Javadoc> jd = td.getJavadoc();
        String desc = jd.map(d -> cleanDescription(d.getDescription())).orElse("");
        String summary = firstSentence(desc);
        if (!summary.isEmpty()) md.append("> ").append(summary).append("\n\n");
        appendDeprecated(md, td.isAnnotationPresent("Deprecated"), jd);

        String usage = restAfterSummary(desc, summary);
        if (!usage.isEmpty()) md.append("## Usage\n\n").append(usage).append("\n\n");

        renderSections(md, td, "###", td.getNameAsString(), true);

        // trim trailing blank lines to a single newline
        return md.toString().replaceAll("\\s+$", "") + "\n";
    }

    /**
     * Renders Constructors/Methods/Constants/Fields/Enum Constants/Elements/
     * Inner Types for a type. {@code hLevel} is the heading level for member
     * signatures ("###" top-level, "####" inner). Inner types keep full docs
     * for their members but only first-sentence summaries.
     */
    private void renderSections(StringBuilder md, TypeDeclaration<?> td, String hLevel,
                                String qualName, boolean topLevel) {
        boolean ifaceLike = isInterfaceLike(td);
        List<ConstructorDeclaration> ctors = new ArrayList<>();
        List<MethodDeclaration> methods = new ArrayList<>();
        List<FieldDeclaration> constants = new ArrayList<>();
        List<FieldDeclaration> fields = new ArrayList<>();
        List<AnnotationMemberDeclaration> elements = new ArrayList<>();
        List<TypeDeclaration<?>> inners = new ArrayList<>();

        for (BodyDeclaration<?> m : td.getMembers()) {
            if (m instanceof ConstructorDeclaration c
                    && !(td instanceof EnumDeclaration)
                    && memberIncluded(c.getModifiers(), ifaceLike)) ctors.add(c);
            else if (m instanceof MethodDeclaration md2
                    && memberIncluded(md2.getModifiers(), ifaceLike)) methods.add(md2);
            else if (m instanceof FieldDeclaration f
                    && memberIncluded(f.getModifiers(), ifaceLike)) {
                if (ifaceLike || (f.isStatic() && f.isFinal())) constants.add(f);
                else fields.add(f);
            } else if (m instanceof AnnotationMemberDeclaration am) elements.add(am);
            else if (m instanceof TypeDeclaration<?> t
                    && memberIncluded(t.getModifiers(), ifaceLike)) inners.add(t);
        }

        if (td instanceof EnumDeclaration e && !e.getEntries().isEmpty()) {
            section(md, topLevel, "Enum Constants");
            for (EnumConstantDeclaration ec : e.getEntries()) {
                md.append(hLevel).append(" `").append(ec.getNameAsString()).append("`\n");
                String s = ec.getJavadoc()
                        .map(d -> firstSentence(cleanDescription(d.getDescription()))).orElse("");
                if (!s.isEmpty()) md.append(s).append("\n");
                md.append("\n");
            }
        }

        if (!ctors.isEmpty()) {
            section(md, topLevel, "Constructors");
            for (ConstructorDeclaration c : ctors)
                renderCallable(md, hLevel, signature(c.getDeclarationAsString(true, true, true)),
                        c.getJavadoc(), c.isAnnotationPresent("Deprecated"), topLevel);
        }

        if (!methods.isEmpty()) {
            section(md, topLevel, "Methods");
            for (MethodDeclaration m : methods)
                renderCallable(md, hLevel, signature(m.getDeclarationAsString(true, true, true)),
                        m.getJavadoc(), m.isAnnotationPresent("Deprecated"), topLevel);
        }

        if (!elements.isEmpty()) {
            section(md, topLevel, "Elements");
            for (AnnotationMemberDeclaration am : elements) {
                String sig = am.getTypeAsString() + " " + am.getNameAsString() + "()"
                        + am.getDefaultValue().map(v -> " default " + v).orElse("");
                renderCallable(md, hLevel, sig, am.getJavadoc(), false, topLevel);
            }
        }

        if (!constants.isEmpty()) {
            section(md, topLevel, "Constants");
            for (FieldDeclaration f : constants) {
                for (VariableDeclarator v : f.getVariables()) {
                    StringBuilder sig = new StringBuilder();
                    if (hasMod(f.getModifiers(), Modifier.Keyword.PROTECTED))
                        sig.append("protected ");
                    sig.append("static final ").append(v.getTypeAsString()).append(" ")
                            .append(v.getNameAsString());
                    v.getInitializer().ifPresent(init -> {
                        String s = init.toString();
                        if (s.length() <= 60 && !s.contains("\n")) sig.append(" = ").append(s);
                    });
                    md.append(hLevel).append(" `").append(sig).append("`\n");
                    String s = f.getJavadoc()
                            .map(d -> firstSentence(cleanDescription(d.getDescription())))
                            .orElse("");
                    if (!s.isEmpty()) md.append(s).append("\n");
                    md.append("\n");
                }
            }
        }

        if (!fields.isEmpty()) {
            section(md, topLevel, "Fields");
            for (FieldDeclaration f : fields) {
                for (VariableDeclarator v : f.getVariables()) {
                    StringBuilder sig = new StringBuilder();
                    sig.append(hasMod(f.getModifiers(), Modifier.Keyword.PROTECTED)
                            ? "protected " : "");
                    if (f.isStatic()) sig.append("static ");
                    if (f.isFinal()) sig.append("final ");
                    sig.append(v.getTypeAsString()).append(" ").append(v.getNameAsString());
                    md.append(hLevel).append(" `").append(sig).append("`\n");
                    String s = f.getJavadoc()
                            .map(d -> firstSentence(cleanDescription(d.getDescription())))
                            .orElse("");
                    if (!s.isEmpty()) md.append(s).append("\n");
                    md.append("\n");
                }
            }
        }

        if (!inners.isEmpty() && topLevel) md.append("## Inner Types\n\n");
        for (TypeDeclaration<?> t : inners) {
            String innerQual = qualName + "." + t.getNameAsString();
            StringBuilder head = new StringBuilder();
            if (hasMod(t.getModifiers(), Modifier.Keyword.STATIC) || ifaceLike)
                head.append("static ");
            if (hasMod(t.getModifiers(), Modifier.Keyword.ABSTRACT) && !isInterfaceLike(t))
                head.append("abstract ");
            head.append(kindOf(t)).append(" ").append(innerQual);
            md.append("### `").append(head).append("`\n");
            String s = t.getJavadoc()
                    .map(d -> firstSentence(cleanDescription(d.getDescription()))).orElse("");
            if (!s.isEmpty()) md.append("> ").append(s).append("\n");
            md.append("\n");
            renderSections(md, t, "####", innerQual, false);
        }
    }

    private static void section(StringBuilder md, boolean topLevel, String title) {
        if (topLevel) md.append("## ").append(title).append("\n\n");
    }

    private void renderCallable(StringBuilder md, String hLevel, String sig,
                                Optional<Javadoc> jd, boolean deprecatedAnn, boolean fullDoc) {
        md.append(hLevel).append(" `").append(sig).append("`\n");
        appendDeprecated(md, deprecatedAnn, jd);
        String desc = jd.map(d -> cleanDescription(d.getDescription())).orElse("");
        if (!desc.isEmpty()) {
            md.append(fullDoc ? desc : firstSentence(desc)).append("\n");
        }
        if (jd.isPresent()) {
            for (JavadocBlockTag t : jd.get().getBlockTags()) {
                String tn = t.getType().name();
                if (tn.equals("THROWS") || tn.equals("EXCEPTION")) {
                    md.append("- **Throws**: `").append(t.getName().orElse("?")).append("` — ")
                            .append(oneLine(cleanDescription(t.getContent()))).append("\n");
                }
            }
        }
        md.append("\n");
    }

    private void appendDeprecated(StringBuilder md, boolean deprecatedAnn, Optional<Javadoc> jd) {
        String reason = jd.flatMap(d -> d.getBlockTags().stream()
                .filter(t -> t.getType().name().equals("DEPRECATED"))
                .map(t -> oneLine(cleanDescription(t.getContent())))
                .findFirst()).orElse("");
        if (deprecatedAnn || !reason.isEmpty())
            md.append("**Deprecated.** ").append(reason).append("\n\n");
    }

    private static String signature(String declaration) {
        return declaration.replaceFirst("^public ", "").trim();
    }

    private static String joinNodes(NodeList<?> nodes) {
        StringBuilder sb = new StringBuilder();
        for (Object n : nodes) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(n);
        }
        return sb.toString();
    }

    private static String backtickJoin(NodeList<?> nodes) {
        StringBuilder sb = new StringBuilder();
        for (Object n : nodes) {
            if (sb.length() > 0) sb.append(", ");
            sb.append("`").append(n).append("`");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------- manifest

    private String renderManifest(String coords, Path jar, String note,
                                  TreeMap<String, PkgInfo> packages, int classCount) {
        String[] gav = coords.split(":");
        String home = System.getProperty("user.home");
        String jarDisplay = jar.toAbsolutePath().toString();
        if (jarDisplay.startsWith(home)) jarDisplay = "~" + jarDisplay.substring(home.length());

        StringBuilder md = new StringBuilder();
        md.append("# ").append(gav[1]).append(" ").append(gav[2]).append("\n\n");
        md.append("- **Coordinates**: `").append(coords).append("`\n");
        md.append("- **Format**: 2\n");
        md.append("- **Source**: sources\n");
        md.append("- **Source JAR**: `").append(jarDisplay).append("`\n");
        md.append("- **Extracted**: ").append(LocalDate.now()).append("\n");
        md.append("- **Classes**: ").append(classCount).append("\n");
        md.append("- **Generator**: java-codex-extract (JavaParser)\n");
        if (note != null && !note.isBlank()) md.append("\n> ").append(note.trim()).append("\n");
        md.append("\n## Packages\n\n");

        for (Map.Entry<String, PkgInfo> e : packages.entrySet()) {
            PkgInfo pi = e.getValue();
            md.append("### ").append(e.getKey().isEmpty() ? "(default)" : e.getKey());
            if (pi.internal) md.append("  *(internal)*");
            md.append("\n");
            if (!pi.description.isEmpty()) md.append(pi.description).append("\n");
            for (Map.Entry<String, String> t : pi.types.entrySet()) {
                md.append("- ").append(t.getKey());
                if (!t.getValue().equals("class")) md.append(" (").append(t.getValue()).append(")");
                md.append("\n");
            }
            md.append("\n");
        }
        return md.toString().replaceAll("\\s+$", "") + "\n";
    }

    // ------------------------------------------- Javadoc -> Markdown cleanup

    private static final Pattern PRE_RE = Pattern.compile("(?is)<pre[^>]*>(.*?)</pre>");
    private static final Pattern CODE_RE = Pattern.compile("(?is)<(?:code|tt)[^>]*>(.*?)</(?:code|tt)>");
    private static final Pattern TAG_RE = Pattern.compile("(?s)</?[a-zA-Z][^>\u0005\u0006]*>|<!--.*?-->");
    private static final Pattern PH_RE = Pattern.compile("\u0005(\\d+)\u0006");

    private String cleanDescription(JavadocDescription d) {
        List<Seg> segs = new ArrayList<>();
        String s = assemble(d, segs);
        s = extractAll(PRE_RE, s, segs, SEG_PRE, null);
        s = extractAll(CODE_RE, s, segs, SEG_CODE, c -> unescape(TAG_RE.matcher(c).replaceAll("")));
        s = s.replaceAll("(?i)</?p[^>]*>", "\n\n")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)<li[^>]*>", "\n- ")
                .replaceAll("(?i)</li>", "")
                .replaceAll("(?i)</?(ul|ol|dl|blockquote)[^>]*>", "\n")
                .replaceAll("(?i)<dt[^>]*>", "\n- **")
                .replaceAll("(?i)</dt>", "**")
                .replaceAll("(?i)<dd[^>]*>", ": ")
                .replaceAll("(?i)</dd>", "")
                .replaceAll("(?i)</?(b|strong)>", "**")
                .replaceAll("(?i)</?(i|em|var)>", "*");
        s = TAG_RE.matcher(s).replaceAll("");
        s = unescape(s);
        s = restore(s, segs);
        s = s.replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("[ \t]+\n", "\n")
                .replaceAll("\n{3,}", "\n\n");
        return s.strip();
    }

    /** Flattens Javadoc description elements; inline code tags become placeholders. */
    private static String assemble(JavadocDescription d, List<Seg> segs) {
        StringBuilder sb = new StringBuilder();
        for (JavadocDescriptionElement el : d.getElements()) {
            if (el instanceof JavadocInlineTag t) {
                String c = t.getContent() == null ? "" : t.getContent().trim();
                switch (t.getType().name()) {
                    case "CODE", "LITERAL", "VALUE", "LINK", "LINKPLAIN" -> {
                        segs.add(new Seg(SEG_CODE, c));
                        sb.append('\u0005').append(segs.size() - 1).append('\u0006');
                    }
                    case "INHERIT_DOC", "DOC_ROOT" -> { /* drop */ }
                    default -> sb.append(c);
                }
            } else {
                sb.append(el.toText());
            }
        }
        return sb.toString();
    }

    private static String extractAll(Pattern p, String s, List<Seg> segs, int kind,
                                     java.util.function.UnaryOperator<String> transform) {
        Matcher m = p.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String content = m.group(1);
            if (transform != null) content = transform.apply(content);
            segs.add(new Seg(kind, content));
            m.appendReplacement(sb,
                    Matcher.quoteReplacement("\u0005" + (segs.size() - 1) + "\u0006"));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** Expands placeholders: PRE -> fenced block, CODE -> inline span or fenced block. */
    private static String restore(String s, List<Seg> segs) {
        Matcher m = PH_RE.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            Seg seg = segs.get(Integer.parseInt(m.group(1)));
            String out;
            if (seg.kind() == SEG_PRE) {
                String inner = unescape(TAG_RE.matcher(seg.content()).replaceAll(""));
                inner = restoreRaw(inner, segs);
                out = fence(inner);
            } else {
                String inner = restoreRaw(seg.content(), segs);
                if (inner.isEmpty()) out = "";
                else if (inner.contains("\n")) out = fence(inner);
                else out = "`" + inner.replace("`", "'") + "`";
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(out));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** Expands nested placeholders to raw content (no backticks/fences). */
    private static String restoreRaw(String s, List<Seg> segs) {
        if (s.indexOf('\u0005') < 0) return s;
        Matcher m = PH_RE.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            Seg seg = segs.get(Integer.parseInt(m.group(1)));
            m.appendReplacement(sb, Matcher.quoteReplacement(restoreRaw(seg.content(), segs)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String fence(String code) {
        return "\n\n```java\n" + code.strip() + "\n```\n\n";
    }

    private static String unescape(String s) {
        s = s.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&nbsp;", " ").replace("&#64;", "@").replace("&#039;", "'");
        Matcher m = Pattern.compile("&#(\\d+);").matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            int cp = Integer.parseInt(m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
        }
        m.appendTail(sb);
        return sb.toString().replace("&amp;", "&");
    }

    private static String oneLine(String s) {
        return s.replaceAll("\\s+", " ").trim();
    }

    /** First sentence of a cleaned description; empty if it starts with a code block. */
    private static String firstSentence(String md) {
        if (md.isEmpty()) return "";
        String head = md;
        int para = md.indexOf("\n\n");
        if (para > 0) head = md.substring(0, para);
        if (head.startsWith("```")) return "";
        Matcher m = Pattern.compile("(?s)^(.*?\\.)(?=\\s|$)").matcher(head);
        String s = m.find() ? m.group(1) : head;
        s = s.replace('\n', ' ').trim();
        if (s.length() > 400) s = s.substring(0, 397) + "...";
        return s;
    }

    /** Description content after the summary sentence — becomes the Usage section. */
    private static String restAfterSummary(String md, String summary) {
        if (md.isEmpty()) return "";
        if (summary.isEmpty()) return md; // description starts with a code block
        Matcher m = Pattern.compile("(?s)^(.*?\\.)(?=\\s|$)").matcher(md);
        if (m.find()) return md.substring(m.end(1)).strip();
        return "";
    }
}
