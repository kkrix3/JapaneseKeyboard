package sumire.diagnostics;

import static org.junit.Assert.*;
import org.junit.Test;
import org.objectweb.asm.*;
import java.io.File;
import java.util.*;
import java.util.jar.*;
import java.util.zip.ZipFile;

public class FreezeVisitorTest {
    @Test public void publishedClassesContainEveryExpectedHook() throws Exception {
        Set<String> matched = new HashSet<>();
        for (String path : System.getProperty("probe.fixtures").split(File.pathSeparator)) {
            try (ZipFile aar = new ZipFile(path);
                 JarInputStream jar = new JarInputStream(aar.getInputStream(aar.getEntry("classes.jar")))) {
                for (JarEntry entry; (entry = jar.getNextJarEntry()) != null;) {
                    if (!entry.getName().endsWith(".class")) continue;
                    ClassReader original = new ClassReader(jar.readAllBytes());
                    if (!FreezeVisitor.supports(original.getClassName())) continue;
                    ClassWriter output = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                    original.accept(new FreezeVisitor(original.getClassName(), output), 0);
                    assertEquals(original.getClassName(), new ClassReader(output.toByteArray()).getClassName());
                    assertTrue(matched.add(original.getClassName()));
                }
            }
        }
        assertEquals(6, matched.size());
    }

    @Test public void unsupportedClassShapeFailsBeforePackaging() {
        var visitor = new FreezeVisitor("androidx/emoji2/text/EmojiCompat", new ClassWriter(0));
        assertThrows(IllegalStateException.class, visitor::visitEnd);
    }
}
