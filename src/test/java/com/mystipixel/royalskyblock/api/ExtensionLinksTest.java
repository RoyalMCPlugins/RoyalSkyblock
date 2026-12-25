package com.mystipixel.royalskyblock.api;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// RoyalGarden and the extensions are compiled against an older RoyalSkyblock than the one they run in. A method they
// call that changed its signature, even by gaining a parameter with a default, only fails on a server, as a
// NoSuchMethodError at startup. Keep the old signature next to the new one (@JvmOverloads in Kotlin).
class ExtensionLinksTest {

    private static final String ROOT = "com/mystipixel/royalskyblock/";

    @Test
    void everythingTheExtensionsLinkToIsStillThere() throws IOException {
        List<String> links = Files.readAllLines(Path.of("src/test/resources/extension-links.txt")).stream()
                .filter(line -> !line.startsWith("#") && !line.isBlank()).toList();
        assertTrue(links.size() > 90, "the list came out suspiciously small: " + links.size());
        List<String> missing = new ArrayList<>();
        for (String link : links) {
            String[] parts = link.split(" ");
            if (!exists(ROOT + parts[0], parts[1], parts[2])) {
                missing.add(link);
            }
        }
        assertEquals(List.of(), missing);
    }

    // Read from the class files: loading the classes would need libreforge, which only a server has. Looked up the way
    // the JVM links it, by exact descriptor and then in the parents, as far as they are ours.
    private static boolean exists(String owner, String name, String descriptor) throws IOException {
        ClassModel type;
        try (InputStream in = ExtensionLinksTest.class.getResourceAsStream("/" + owner + ".class")) {
            if (in == null) {
                return false;
            }
            type = ClassFile.of().parse(in.readAllBytes());
        }
        if (type.methods().stream().anyMatch(method -> method.methodName().equalsString(name)
                && method.methodType().equalsString(descriptor))
                || type.fields().stream().anyMatch(field -> field.fieldName().equalsString(name)
                && field.fieldType().equalsString(descriptor))) {
            return true;
        }
        List<ClassEntry> parents = new ArrayList<>(type.interfaces());
        type.superclass().ifPresent(parents::add);
        for (ClassEntry parent : parents) {
            if (parent.asInternalName().startsWith(ROOT) && exists(parent.asInternalName(), name, descriptor)) {
                return true;
            }
        }
        return false;
    }
}
