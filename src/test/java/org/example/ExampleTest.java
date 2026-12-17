package org.example;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ExampleTest {
    @Test
    void analyzesSampleJar() throws IOException {
        var types = Example.readTypes(Path.of("src/main/resources/sample.jar"));
        var report = Example.analyze(types);
        var project = report.project();
        var point = metricsFor(report, "Point");

        assertEquals(8, project.classCount());
        assertEquals(8, report.classes().size());
        assertEquals(1, project.maxInheritanceDepth());
        assertEquals(0.625, project.averageInheritanceDepth(), 1e-9);
        assertEquals(0.875, project.averageFieldCount(), 1e-9);
        assertEquals(0.750, project.averageOverriddenMethods(), 1e-9);
        assertAbc(project.abc(), 6, 35, 7);

        assertEquals(1, point.depth());
        assertEquals(1, point.fields());
        assertEquals(1, point.overrides());
        assertAbc(point.abc(), 0, 1, 0);
    }

    @Test
    void countsSwitchesAndSkipsIncrement() throws IOException {
        var type = readFixture("AbcFixture");
        var report = Example.analyze(Map.of(type.name, type));

        assertAbc(report.classes().getFirst().abc(), 1, 2, 3);
        assertAbc(report.project().abc(), 1, 2, 3);
    }

    @Test
    void countsGenericImplementationOnceAndSkipsOverloads() throws IOException {
        var base = readFixture("Base");
        var middle = readFixture("Middle");
        var child = readFixture("Child");
        var provider = readFixture("Provider");
        var stringProvider = readFixture("StringProvider");

        var report = Example.analyze(Map.of(
                base.name, base,
                middle.name, middle,
                child.name, child,
                provider.name, provider,
                stringProvider.name, stringProvider));

        var childMetrics = metricsFor(report, child.name);
        assertEquals(2, childMetrics.depth());
        assertEquals(1, childMetrics.overrides());
    }

    @Test
    void returnsZeroMetricsForEmptyInput() throws IOException {
        var report = Example.analyze(Map.of());
        var project = report.project();

        assertEquals(0, report.classes().size());
        assertEquals(0, project.classCount());
        assertEquals(0, project.maxInheritanceDepth());
        assertEquals(0.0, project.averageInheritanceDepth(), 1e-9);
        assertEquals(0.0, project.averageFieldCount(), 1e-9);
        assertEquals(0.0, project.averageOverriddenMethods(), 1e-9);
        assertAbc(project.abc(), 0, 0, 0);
    }

    private static Example.ClassMetrics metricsFor(Example.Report report, String name) {
        return report.classes().stream()
                .filter(type -> type.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static void assertAbc(Example.Abc abc, long a, long b, long c) {
        assertEquals(a, abc.a());
        assertEquals(b, abc.b());
        assertEquals(c, abc.c());
        assertEquals(Math.sqrt(a * a + b * b + c * c), abc.value(), 1e-9);
    }

    private static ClassNode readFixture(String name) throws IOException {
        String resource = "ExampleTest$" + name + ".class";
        try (var input = ExampleTest.class.getResourceAsStream(resource)) {
            assertNotNull(input, resource);
            var type = new ClassNode();
            new ClassReader(input).accept(type, 0);
            return type;
        }
    }

    static final class AbcFixture {
        static {
            init();
        }

        private static void init() {}

        static int denseSwitch(int input) {
            int count = 0;
            count++;

            if (input == 0) {
                return count;
            }

            return switch (input) {
                case 1, 2, 3 -> count;
                default -> 0;
            };
        }

        static int sparseSwitch(int input) {
            return switch (input) {
                case 10, 100, 1000 -> 1;
                default -> 0;
            };
        }
    }

    interface Provider<T> {
        T get();
    }

    interface StringProvider {
        String get();
    }

    static class Base {
        public void process(int value) {}

        private void hidden() {}

        static void helper() {}
    }

    abstract static class Middle extends Base implements Provider<String> {}

    static final class Child extends Middle implements StringProvider {
        @Override
        public String get() {
            return "";
        }

        public void process(String value) {}

        public void hidden() {}

        static void helper() {}
    }
}