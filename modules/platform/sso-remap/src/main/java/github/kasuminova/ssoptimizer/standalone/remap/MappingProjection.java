package github.kasuminova.ssoptimizer.standalone.remap;

import net.fabricmc.mappingio.adapter.ForwardingMappingVisitor;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
import net.fabricmc.tinyremapper.IMappingProvider;
import net.fabricmc.tinyremapper.TinyUtils;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

final class MappingProjection {

    private final MemoryMappingTree   tree;
    private final Map<String, String> classes;
    private final Set<String>         namedOnly;

    private MappingProjection(final MemoryMappingTree tree, final Map<String, String> classes,
                              final Set<String> namedOnly) {
        this.tree = tree;
        this.classes = Map.copyOf(classes);
        this.namedOnly = Set.copyOf(namedOnly);
    }

    static MappingProjection read(final Path mapping) throws IOException {
        final MemoryMappingTree tree = TinyMappings.readObfToNamed(mapping, true,
                target -> new ForwardingMappingVisitor(target) {

                    private final Set<String> seenClasses = new HashSet<>();
                    private final Set<MemberKey> seenMembers = new HashSet<>();

                    private @Nullable String owner;

                    @Override
                    public boolean visitClass(final String name) throws IOException {
                        if (!seenClasses.add(name)) {
                            throw new PreparationException.Conflict("Repeated class mapping in " + mapping + ": " + name);
                        }
                        owner = name;
                        return super.visitClass(name);
                    }

                    @Override
                    public boolean visitField(final String name, final @Nullable String descriptor) throws IOException {
                        unique("field", name, descriptor);
                        return super.visitField(name, descriptor);
                    }

                    @Override
                    public boolean visitMethod(final String name, final @Nullable String descriptor) throws IOException {
                        unique("method", name, descriptor);
                        return super.visitMethod(name, descriptor);
                    }

                    private void unique(final String kind, final String name, final @Nullable String descriptor) throws IOException {
                        if (owner == null || descriptor == null || !seenMembers.add(new MemberKey(owner, kind, name, descriptor))) {
                            throw new PreparationException.Conflict("Repeated or incomplete " + kind + " mapping in " + mapping
                                    + ": " + owner + "." + name + descriptor);
                        }
                    }

                },
                PreparationException.Input::new);
        final int named = tree.getNamespaceId("named");
        final Map<String, String> classes = new HashMap<>();
        final Map<String, String> destinations = new HashMap<>();
        for (var entry : tree.getClasses()) {
            final String source = entry.getSrcName();
            final String dst = entry.getDstName(named);
            final String target = dst == null ? source : dst;
            validateClassName(source, mapping);
            validateClassName(target, mapping);
            final String previous = destinations.putIfAbsent(target, source);
            if (previous != null && !previous.equals(source)) {
                throw new PreparationException.Conflict("Class mapping collision: " + previous + " and " + source + " -> " + target);
            }
            classes.put(source, target);
        }
        if (classes.isEmpty()) {
            throw new PreparationException.Input("Mapping contains no classes: " + mapping);
        }
        final Set<String> namedOnly = new HashSet<>(destinations.keySet());
        namedOnly.removeAll(classes.keySet());
        return new MappingProjection(tree, classes, namedOnly);
    }

    IMappingProvider provider() {
        return TinyUtils.createMappingProvider(tree, "obf", "named");
    }

    IMappingProvider reverseProvider() {
        return TinyUtils.createMappingProvider(tree, "named", "obf");
    }

    String mapClass(final String name) {
        return classes.getOrDefault(name, name);
    }

    boolean isNamedOnly(final String name) {
        return namedOnly.contains(name);
    }

    private record MemberKey(String owner, String kind, String name, String descriptor) {
    }

    private static void validateClassName(final String name, final Path mapping) throws IOException {
        if (name.isEmpty() || name.startsWith("/") || name.endsWith("/") || name.contains("//")
                || name.indexOf('.') >= 0 || name.indexOf(';') >= 0 || name.indexOf('[') >= 0) {
            throw new PreparationException.Input("Invalid class name in " + mapping + ": " + name);
        }
    }

}
