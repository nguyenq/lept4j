package net.sourceforge.lept4j.util;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.JarURLConnection;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import com.sun.jna.Platform;

import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

public class LoadLibsTest {

    @Test
    public void tempDirIsNotPredictable() {
        assertNotEquals(new File(System.getProperty("java.io.tmpdir"), "lept4j"), new File(LoadLibs.LEPT4J_TEMP_DIR));
    }

    @Test
    public void tempDirIsAccessibleByOwnerOnly() throws IOException {
        assumeFalse(Platform.isWindows());
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(Path.of(LoadLibs.LEPT4J_TEMP_DIR))));
    }

    @Test
    public void currentUserDoesNotDependOnUserNameProperty() throws IOException {
        String userName = System.setProperty("user.name", "no_such_user");
        try {
            assertEquals(Files.getOwner(Path.of(LoadLibs.LEPT4J_TEMP_DIR)), LoadLibs.getCurrentUser());
        } finally {
            System.setProperty("user.name", userName);
        }
    }

    @Test
    public void tempDirRemovedBySystemIsCreatedAgain() throws IOException {
        assumeFalse(Platform.isWindows()); // loaded libraries cannot be deleted
        FileUtils.deleteDirectory(new File(LoadLibs.LEPT4J_TEMP_DIR));
        assertTrue(LoadLibs.extractNativeResources("com/sun/jna/win32-x86-64").exists());
        tempDirIsAccessibleByOwnerOnly();
    }

    @Test
    public void tempDirReplacedByAnotherUserIsNotUsed(@TempDir Path dir) throws IOException {
        assumeFalse(Platform.isWindows());
        Path tempDir = Path.of(LoadLibs.LEPT4J_TEMP_DIR);
        Path original = Files.move(tempDir, dir.resolve("original"));
        try {
            Files.createSymbolicLink(tempDir, Files.createDirectory(dir.resolve("other")));
            assertNull(LoadLibs.extractNativeResources("com/sun/jna/win32-x86-64"));
        } finally {
            Files.deleteIfExists(tempDir);
            Files.move(original, tempDir);
        }
    }

    @Test
    public void extractedFileMatchesResource() throws IOException {
        File folder = LoadLibs.extractNativeResources("win32-x86-64");
        String filename = "libleptonica1870.dll";
        try (InputStream is = LoadLibs.class.getResourceAsStream("/win32-x86-64/" + filename)) {
            assertArrayEquals(is.readAllBytes(), Files.readAllBytes(folder.toPath().resolve(filename)));
        }
    }

    @Test
    public void repeatedExtractionReusesFiles() throws IOException {
        File first = LoadLibs.extractNativeResources("win32-x86-64");
        Path file = first.toPath().resolve("libleptonica1870.dll");
        FileTime marker = FileTime.fromMillis(1_000_000_000_000L);
        Files.setLastModifiedTime(file, marker);

        assertEquals(first, LoadLibs.extractNativeResources("win32-x86-64"));
        assertEquals(marker, Files.getLastModifiedTime(file));
    }

    @Test
    public void missingResourceIsNotExtracted() {
        assertNull(LoadLibs.extractNativeResources("no-such-platform"));
    }

    /**
     * Application servers and OSGi containers do not serve resources from
     * "jar:" or "file:" URLs, e.g. "vfs:" in WildFly. JNA can still load the
     * library from there.
     */
    @Test
    public void unknownResourceUrlDoesNotBreakInitialization() {
        ClassLoader container = new ClassLoader(LoadLibs.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.startsWith(LoadLibs.class.getPackageName())) {
                    return super.loadClass(name, resolve);
                }
                try (InputStream is = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    byte[] bytes = is.readAllBytes();
                    return defineClass(name, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }

            @Override
            public URL getResource(String name) {
                try {
                    return new URL(null, "vfs:/app.war/WEB-INF/lib/lept4j.jar/" + name, new URLStreamHandler() {
                        @Override
                        protected URLConnection openConnection(URL url) {
                            return new URLConnection(url) {
                                @Override
                                public void connect() {
                                }
                            };
                        }
                    });
                } catch (MalformedURLException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        assertDoesNotThrow(() -> Class.forName(LoadLibs.class.getName(), true, container));
    }

    @Test
    public void jarEntriesAreExtracted(@TempDir Path dir) throws IOException {
        Path target = dir.resolve("out").resolve("native");
        LoadLibs.copyJarResourceToDirectory(openJar(dir, "native/sub/lib.so"), target.toFile());
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(target.resolve("sub").resolve("lib.so")));
    }

    @Test
    public void jarFileIsClosedAfterExtraction(@TempDir Path dir) throws IOException {
        JarURLConnection connection = openJar(dir, "native/lib.so");
        LoadLibs.copyJarResourceToDirectory(connection, dir.resolve("out").toFile());
        assertThrows(IllegalStateException.class, () -> connection.getJarFile().entries());
    }

    @Test
    public void jarFileUsedByOtherCodeStaysOpen() throws IOException {
        String resource = "com/sun/jna/win32-x86-64"; // any folder inside a JAR
        URL url = LoadLibs.class.getClassLoader().getResource(resource);
        JarFile shared = ((JarURLConnection) url.openConnection()).getJarFile();
        assertTrue(LoadLibs.extractNativeResources(resource).exists());
        assertDoesNotThrow(shared::entries);
    }

    @Test
    public void jarEntryCannotEscapeTargetFolder(@TempDir Path dir) throws IOException {
        Path target = dir.resolve("out").resolve("native");
        LoadLibs.copyJarResourceToDirectory(openJar(dir, "native/../../escaped.so"), target.toFile());
        assertFalse(Files.exists(dir.resolve("escaped.so")));
    }

    private static JarURLConnection openJar(Path dir, String entryName) throws IOException {
        Path jar = dir.resolve("test.jar");
        try (OutputStream os = Files.newOutputStream(jar); JarOutputStream jos = new JarOutputStream(os)) {
            jos.putNextEntry(new JarEntry("native/"));
            jos.closeEntry();
            jos.putNextEntry(new JarEntry(entryName));
            jos.write(new byte[]{1, 2, 3});
            jos.closeEntry();
        }
        URI jarUri = URI.create("jar:" + jar.toUri() + "!/native/");
        JarURLConnection connection = (JarURLConnection) jarUri.toURL().openConnection();
        connection.setUseCaches(false);
        return connection;
    }
}
