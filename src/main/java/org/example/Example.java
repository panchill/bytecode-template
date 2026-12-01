package org.example;

import com.google.gson.GsonBuilder;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;

public class Example {
    public static void main(String[] args) {
        if (args.length != 2) {
            System.err.println("Usage: <input.jar> <report.json>");
            System.exit(2);
            return;
        }
        try {
            Path input = Path.of(args[0]);
            Path output = Path.of(args[1]).toAbsolutePath().normalize();

            if (input.toAbsolutePath().normalize().equals(output) || (Files.exists(output) && Files.isSameFile(input, output))) {
                throw new IOException("Input JAR and output report must be different files");
            }
            Report report = analyze(readTypes(input));
            writeJson(report, output);
            printReport(report);
            System.out.println("Report saved: " + output);
        } catch (IOException | InvalidPathException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    static Map<String, ClassNode> readTypes(Path path) throws IOException {
        Map<String, ClassNode> types = new LinkedHashMap<>();
        try (var jar = new JarFile(path.toFile())) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class") || name.startsWith("META-INF/versions/") || name.equals("module-info.class") || name.equals("package-info.class") || name.endsWith("/package-info.class")) {
                    continue;
                }
                try (var input = jar.getInputStream(entry)) {
                    var type = new ClassNode();
                    new ClassReader(input).accept(type, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                    types.put(type.name, type);
                } catch (RuntimeException e) {
                    throw new IOException("Cannot parse " + name + " in " + path, e);
                }
            }
        }
        return types;
    }

    private static void writeJson(Report report, Path output) throws IOException {
        var gson = new GsonBuilder().setPrettyPrinting().create();
        Path temporary = Files.createTempFile(output.getParent(), "report-", ".tmp");
        try {
            Files.writeString(temporary, gson.toJson(report) + System.lineSeparator());
            try {
                Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static Report analyze(Map<String, ClassNode> types) throws IOException {
        List<ClassMetrics> classes = new ArrayList<>();
        int maxDepth = 0;
        long totalDepth = 0;
        long totalFields = 0;
        long totalOverrides = 0;
        long totalA = 0;
        long totalB = 0;
        long totalC = 0;
        for (ClassNode type : types.values()) {
            Abc abc = countAbc(type);
            totalA += abc.a();
            totalB += abc.b();
            totalC += abc.c();
            if ((type.access & Opcodes.ACC_INTERFACE) != 0) {
                continue;
            }
            int depth = inheritanceDepth(type, types);
            int fields = type.fields.size();
            int overrides = countOverrides(type, types);
            classes.add(new ClassMetrics(type.name, depth, fields, overrides, abc));
            maxDepth = Math.max(maxDepth, depth);
            totalDepth += depth;
            totalFields += fields;
            totalOverrides += overrides;
        }
        int classCount = classes.size();
        double averageDepth = classCount == 0 ? 0.0 : (double) totalDepth / classCount;
        double averageFields = classCount == 0 ? 0.0 : (double) totalFields / classCount;
        double averageOverrides = classCount == 0 ? 0.0 : (double) totalOverrides / classCount;
        var project = new ProjectMetrics(
                classCount, maxDepth, averageDepth, averageFields, averageOverrides,
                new Abc(totalA, totalB, totalC));
        return new Report(project, classes);
    }

    private static void printReport(Report report) {
        for (ClassMetrics type : report.classes()) {
            Abc abc = type.abc();
            System.out.printf(Locale.ROOT, "%s | depth=%d | fields=%d | overrides=%d | A=%d | B=%d | C=%d | ABC=%.3f%n", type.name(), type.depth(), type.fields(), type.overrides(), abc.a(), abc.b(), abc.c(), abc.value());
        }
        ProjectMetrics project = report.project();
        Abc abc = project.abc();
        System.out.printf(Locale.ROOT, "%nClasses: %d%n", project.classCount());
        System.out.printf(Locale.ROOT, "Max inheritance depth: %d%n", project.maxInheritanceDepth());
        System.out.printf(Locale.ROOT, "Average inheritance depth: %.3f%n", project.averageInheritanceDepth());
        System.out.printf(Locale.ROOT, "Average field count: %.3f%n", project.averageFieldCount());
        System.out.printf(Locale.ROOT, "Average overridden methods: %.3f%n", project.averageOverriddenMethods());
        System.out.printf(Locale.ROOT, "Project ABC | A=%d | B=%d | C=%d | ABC=%.3f%n", abc.a(), abc.b(), abc.c(), abc.value());
    }

    private static int inheritanceDepth(ClassNode type, Map<String, ClassNode> types)
            throws IOException {
        int depth = 0;
        var visited = new HashSet<String>();
        ClassNode current = type;
        while (current.superName != null) {
            if (!visited.add(current.name)) {
                throw new IOException("Цикл в иерархии наследования: " + current.name);
            }
            ClassNode parent = types.get(current.superName);
            if (parent == null) {
                break;
            }
            depth++;
            current = parent;
        }
        return depth;
    }

    private static Abc countAbc(ClassNode type) {
        long a = 0;
        long b = 0;
        long c = 0;
        for (var method : type.methods) {
            for (var instruction : method.instructions) {
                int opcode = instruction.getOpcode();
                if (opcode >= Opcodes.ISTORE && opcode <= Opcodes.ASTORE) {
                    a++;
                } else if (opcode >= Opcodes.INVOKEVIRTUAL && opcode <= Opcodes.INVOKEDYNAMIC) {
                    b++;
                } else if ((opcode >= Opcodes.IFEQ && opcode <= Opcodes.IF_ACMPNE) || opcode == Opcodes.IFNULL
                        || opcode == Opcodes.IFNONNULL
                        || opcode == Opcodes.TABLESWITCH
                        || opcode == Opcodes.LOOKUPSWITCH) {
                    c++;
                }
            }
        }
        return new Abc(a, b, c);
    }

    record Abc(long a, long b, long c, double value) {
        Abc(long a, long b, long c) {
            this(a, b, c, Math.sqrt((double) a * a + (double) b * b + (double) c * c));
        }
    }

    record ClassMetrics(String name, int depth, int fields, int overrides, Abc abc) { }

    record ProjectMetrics(int classCount, int maxInheritanceDepth, double averageInheritanceDepth, double averageFieldCount, double averageOverriddenMethods, Abc abc) { }

    record Report(ProjectMetrics project, List<ClassMetrics> classes) { }

    private static int countOverrides(ClassNode type, Map<String, ClassNode> types) {
        Set<MethodKey> ancestorMethods = findAncestorMethods(type, types);
        Set<MethodKey> bridgeTargets = new HashSet<>();
        for (MethodNode method : type.methods) {
            if ((method.access & Opcodes.ACC_BRIDGE) == 0 || !ancestorMethods.contains(new MethodKey(method.name, method.desc))) {
                continue;
            }
            for (var instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call && call.owner.equals(type.name) && call.name.equals(method.name) && !call.desc.equals(method.desc)) {
                    bridgeTargets.add(new MethodKey(call.name, call.desc));
                }
            }
        }
        int count = 0;
        for (MethodNode method : type.methods) {
            if (!canOverride(method)) {
                continue;
            }
            var key = new MethodKey(method.name, method.desc);
            if (ancestorMethods.contains(key) || bridgeTargets.contains(key)) {
                count++;
            }
        }
        return count;
    }

    private static Set<MethodKey> findAncestorMethods(ClassNode type, Map<String, ClassNode> types) {
        Set<MethodKey> methods = new HashSet<>();
        Set<String> visited = new HashSet<>();
        var pending = new ArrayDeque<String>();
        addParents(type, pending);
        String typePackage = packageName(type.name);
        while (!pending.isEmpty()) {
            String name = pending.removeFirst();
            if (!visited.add(name)) {
                continue;
            }
            ClassNode ancestor = types.get(name);
            if (ancestor == null) {
                continue;
            }
            boolean samePackage = typePackage.equals(packageName(ancestor.name));
            for (MethodNode method : ancestor.methods) {
                boolean visible = samePackage || (method.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0;
                if (canOverride(method) && visible && (method.access & Opcodes.ACC_FINAL) == 0) {
                    methods.add(new MethodKey(method.name, method.desc));
                }
            }
            addParents(ancestor, pending);
        }
        return methods;
    }

    private static void addParents(ClassNode type, ArrayDeque<String> pending) {
        if (type.superName != null) {
            pending.addLast(type.superName);
        }
        pending.addAll(type.interfaces);
    }

    private static boolean canOverride(MethodNode method) {
        int excluded = Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC | Opcodes.ACC_BRIDGE;
        return !method.name.equals("<init>") && !method.name.equals("<clinit>") && (method.access & excluded) == 0;
    }

    private static String packageName(String className) {
        return className.substring(0, className.lastIndexOf('/') + 1);
    }

    private record MethodKey(String name, String descriptor) {
    }
}