package dev.vexelray.runtime.architecture;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Reads the names a class file mentions, by its constant pool, as {@code vexelray-gui-architecture} does: whatever a
 * class links to, imports, or spells as a string constant, is a UTF-8 entry in its pool. No bytecode library needed.
 */
final class ConstantPool {

    private ConstantPool() {
    }

    /** Every class file in the module that holds {@code anyClass}, by name, mapped to its pool's UTF-8 entries. */
    static Map<String, List<String>> module(Class<?> anyClass) {
        try {
            Path where = Path.of(anyClass.getProtectionDomain().getCodeSource().getLocation().toURI());
            Map<String, List<String>> out = new TreeMap<>();
            if (Files.isDirectory(where)) {
                try (Stream<Path> files = Files.walk(where)) {
                    for (Path f : files.filter(p -> p.toString().endsWith(".class")).toList()) {
                        out.put(where.relativize(f).toString().replace('\\', '/'), utf8(Files.readAllBytes(f)));
                    }
                }
            } else {
                try (JarFile jar = new JarFile(where.toFile())) {
                    for (JarEntry e : jar.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
                        try (InputStream in = jar.getInputStream(e)) {
                            out.put(e.getName(), utf8(in.readAllBytes()));
                        }
                    }
                }
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The pool entries of the class file holding {@code type}. */
    static List<String> of(Class<?> type) {
        String resource = type.getName().replace('.', '/') + ".class";
        try (InputStream in = type.getClassLoader().getResourceAsStream(resource)) {
            return utf8(in.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The UTF-8 entries of a class file's constant pool (JVMS 4.4). */
    static List<String> utf8(byte[] b) {
        List<String> out = new ArrayList<>();
        int count = u2(b, 8);
        int i = 10;
        for (int index = 1; index < count; index++) {
            int tag = b[i] & 0xff;
            switch (tag) {
                case 1 -> {
                    int len = u2(b, i + 1);
                    out.add(new String(b, i + 3, len, StandardCharsets.UTF_8));
                    i += 3 + len;
                }
                case 3, 4, 9, 10, 11, 12, 17, 18 -> i += 5;
                case 5, 6 -> {
                    i += 9;
                    index++;            // a long or a double takes two slots
                }
                case 7, 8, 16, 19, 20 -> i += 3;
                case 15 -> i += 4;
                default -> throw new IllegalArgumentException("constant pool tag " + tag + " at " + i);
            }
        }
        return out;
    }

    private static int u2(byte[] b, int at) {
        return ((b[at] & 0xff) << 8) | (b[at + 1] & 0xff);
    }
}
