package dev.vexelray.runtime.testing;

import javax.annotation.processing.Processor;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Compiles Java sources in-process, with the annotation processors on the class path (the runtime's, and a profile's
 * when its jar is there), and reads back what they said: each diagnostic with the line it is on, and what they
 * generated. What {@code vexelray-framework}'s {@code VexelProcessorTest} did by hand, for any profile's tests.
 *
 * <pre>{@code
 * Compiled c = Compilation.of(
 *         "package app; import dev.vexelray.runtime.api.*; @VexelRuntime(name = \"app\") public final class App {}",
 *         "package app; ... @Component public final class Panel { public Panel(int x) {} public Panel() {} }")
 *     .in(tempDir).run();
 * c.errorAt("2 non-private constructors", "class Panel");
 * }</pre>
 */
public final class Compilation {

    private static final Pattern PACKAGE = Pattern.compile("package\\s+([\\w.]+)\\s*;");
    private static final Pattern TYPE = Pattern.compile("(?:class|record|interface|enum|@interface)\\s+(\\w+)");

    private final List<String> sources;
    private Path dir;
    private List<Processor> processors;
    private final List<String> options = new ArrayList<>();
    private final List<Path> classpath = new ArrayList<>();

    private Compilation(List<String> sources) {
        this.sources = List.copyOf(sources);
    }

    /** Each source is one top-level type; its file is named after the first type it declares. */
    public static Compilation of(String... sources) {
        return new Compilation(List.of(sources));
    }

    /** Where classes and generated sources go: a test's temporary directory. */
    public Compilation in(Path dir) {
        this.dir = dir;
        return this;
    }

    /** These processors and no others; by default, every processor on the class path. */
    public Compilation processors(Processor... processors) {
        this.processors = List.of(processors);
        return this;
    }

    /**
     * More class path ahead of the test's own: another compilation's classes, as a runtime spawned by this one is
     * compiled before it ({@code Compiled#classes()}).
     */
    public Compilation classpath(Path... more) {
        classpath.addAll(List.of(more));
        return this;
    }

    /** More javac options ({@code -Xlint:all}, {@code -Werror}, ...). */
    public Compilation options(String... options) {
        this.options.addAll(List.of(options));
        return this;
    }

    public Compiled run() {
        if (dir == null) {
            throw new IllegalStateException("say where the output goes: in(tempDir)");
        }
        try {
            Map<String, String> byFile = new LinkedHashMap<>();
            List<JavaFileObject> files = new ArrayList<>();
            for (String source : sources) {
                String file = file(source);
                byFile.put(file, source);
                files.add(new SimpleJavaFileObject(URI.create("string:///" + file), JavaFileObject.Kind.SOURCE) {
                    @Override
                    public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                        return source;
                    }
                });
            }
            Path classes = Files.createDirectories(dir.resolve("classes"));
            Path generated = Files.createDirectories(dir.resolve("generated"));
            JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
            DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
            StringBuilder path = new StringBuilder();
            for (Path p : classpath) {
                path.append(p).append(java.io.File.pathSeparatorChar);
            }
            path.append(System.getProperty("java.class.path"));
            List<String> args = new ArrayList<>(List.of("-classpath", path.toString(),
                    "-d", classes.toString(), "-s", generated.toString()));
            args.addAll(options);
            try (StandardJavaFileManager fm = javac.getStandardFileManager(diagnostics, null, null)) {
                JavaCompiler.CompilationTask task = javac.getTask(null, fm, diagnostics, args, null, files);
                List<Processor> ps = processors;
                if (ps == null) {
                    ps = new ArrayList<>();
                    for (Processor p : ServiceLoader.load(Processor.class, Compilation.class.getClassLoader())) {
                        ps.add(p);
                    }
                }
                task.setProcessors(ps);
                boolean ok = task.call();
                return new Compiled(ok, diagnostics.getDiagnostics(), byFile, generated, classes);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** {@code app/Panel.java} for a source in package {@code app} declaring {@code Panel}. */
    static String file(String source) {
        Matcher pkg = PACKAGE.matcher(source);
        Matcher type = TYPE.matcher(source);
        if (!type.find()) {
            throw new IllegalArgumentException("no type declared in:\n" + source);
        }
        String dir = pkg.find() ? pkg.group(1).replace('.', '/') + "/" : "";
        return dir + type.group(1) + ".java";
    }

    /**
     * What a compilation said and made.
     *
     * @param ok          whether it compiled
     * @param diagnostics everything javac and the processors said
     * @param sources     each source by its file, to read a diagnostic's line from
     * @param generated   where generated sources went
     * @param classes     where classes went
     */
    public record Compiled(boolean ok, List<Diagnostic<? extends JavaFileObject>> diagnostics,
                           Map<String, String> sources, Path generated, Path classes) {

        public List<Diagnostic<? extends JavaFileObject>> errors() {
            return of(Diagnostic.Kind.ERROR);
        }

        public List<Diagnostic<? extends JavaFileObject>> notes() {
            return of(Diagnostic.Kind.NOTE);
        }

        private List<Diagnostic<? extends JavaFileObject>> of(Diagnostic.Kind kind) {
            return diagnostics.stream().filter(d -> d.getKind() == kind).toList();
        }

        /** The one error containing {@code fragment}, asserted to sit on the source line containing {@code line}. */
        public Diagnostic<? extends JavaFileObject> errorAt(String fragment, String line) {
            List<Diagnostic<? extends JavaFileObject>> found = errors().stream()
                    .filter(d -> d.getMessage(null).contains(fragment)).toList();
            if (found.size() != 1) {
                fail("expected one error with '" + fragment + "', got " + found.size() + ":\n" + this);
            }
            Diagnostic<? extends JavaFileObject> d = found.get(0);
            if (d.getSource() == null) {
                fail("'" + fragment + "' was reported at no element:\n" + this);
            }
            String at = line(d);
            assertTrue(at.contains(line), "'" + fragment + "' was reported at '" + at.strip() + "', not at '" + line
                    + "'");
            return d;
        }

        /** The source line a diagnostic is on. */
        public String line(Diagnostic<? extends JavaFileObject> d) {
            String uri = d.getSource().toUri().getPath();
            String source = sources.get(uri.startsWith("/") ? uri.substring(1) : uri);
            return source == null ? "" : source.lines().toList().get((int) d.getLineNumber() - 1);
        }

        /** A generated source, by its path under the output: {@code app/AppWiring.java}. */
        public String generated(String path) {
            try {
                return Files.readString(generated.resolve(path));
            } catch (IOException e) {
                throw new UncheckedIOException("nothing was generated at " + path + ":\n" + this, e);
            }
        }

        public boolean wasGenerated(String path) {
            return Files.exists(generated.resolve(path));
        }

        @Override
        public String toString() {
            StringBuilder s = new StringBuilder();
            for (Diagnostic<? extends JavaFileObject> d : diagnostics) {
                s.append(d.getKind()).append(' ')
                        .append(d.getSource() == null ? "" : d.getSource().getName() + ":" + d.getLineNumber())
                        .append(": ").append(d.getMessage(null)).append('\n');
            }
            return s.toString();
        }
    }
}
