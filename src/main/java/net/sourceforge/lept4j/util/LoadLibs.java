/**
 * Copyright @ 2015 Quan Nguyen
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */
package net.sourceforge.lept4j.util;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.logging.Logger;
import java.util.logging.Level;

import org.apache.commons.io.FileUtils;
import org.apache.commons.io.function.IOSupplier;

import com.sun.jna.Native;
import com.sun.jna.Platform;

import net.sourceforge.lept4j.Leptonica;

/**
 * Loads native libraries from JAR or project folder.
 *
 * @author O.J. Sousa Rodrigues
 * @author Quan Nguyen
 */
public class LoadLibs {

    private static final String JNA_LIBRARY_PATH = "jna.library.path";

    /**
     * Native library name.
     */
    public static final String LIB_NAME = "libleptonica1870";
    public static final String LIB_NAME_NON_WIN = "leptonica";

    private final static Logger logger = Logger.getLogger(LoadLibs.class.getName());

    /**
     * Private extraction directory of this JVM, accessible by the current user
     * only, or <code>null</code> if it could not be created.
     */
    public static final String LEPT4J_TEMP_DIR = createTempDir();

    static {
        System.setProperty("jna.encoding", "UTF8");
        String resourcePrefix = Platform.RESOURCE_PREFIX;
        File targetTempFolder = extractNativeResources(resourcePrefix);
        if (targetTempFolder != null && targetTempFolder.exists()) {
            String userCustomizedPath = System.getProperty(JNA_LIBRARY_PATH);
            if (null == userCustomizedPath || userCustomizedPath.isEmpty()) {
                System.setProperty(JNA_LIBRARY_PATH, targetTempFolder.getPath());
            } else {
                System.setProperty(JNA_LIBRARY_PATH, userCustomizedPath + File.pathSeparator + targetTempFolder.getPath());
            }
        }
    }

    /**
     * Loads Leptonica library via JNA.
     *
     * @return Leptonica instance being loaded using
     * <code>Native.loadLibrary()</code>.
     */
    public static Leptonica getLeptonicaInstance() {
        return (Leptonica) Native.load(getLeptonicaLibName(), Leptonica.class);
    }

    /**
     * Gets native library name.
     *
     * @return the name of the Leptonica library to be loaded using the
     * <code>Native.register()</code>.
     */
    public static String getLeptonicaLibName() {
        return Platform.isWindows() ? LIB_NAME : LIB_NAME_NON_WIN;
    }

    /**
     * Extracts Leptonica resources to temp folder. Files already extracted by
     * this JVM are reused.
     *
     * @param dirname resource location
     * @return target location, or <code>null</code> if the resource does not
     * exist or no secure temp folder is available
     */
    public static synchronized File extractNativeResources(String dirname) {
        if (LEPT4J_TEMP_DIR == null) {
            return null;
        }

        File targetTempDir = new File(LEPT4J_TEMP_DIR, dirname);

        try {
            URL leptResourceUrl = LoadLibs.class.getResource(dirname.startsWith("/") ? dirname : "/" + dirname);
            if (leptResourceUrl == null) {
                return null;
            }

            URLConnection urlConnection = leptResourceUrl.openConnection();

            /**
             * Either load from resources from jar or project resource folder.
             */
            if (urlConnection instanceof JarURLConnection) {
                urlConnection.setUseCaches(false); // Do not close a JarFile shared with other code
                copyJarResourceToDirectory((JarURLConnection) urlConnection, targetTempDir);
            } else {
                File resourceDir = new File(leptResourceUrl.toURI());
                for (File resourceFile : FileUtils.listFiles(resourceDir, null, true)) {
                    Path relativePath = resourceDir.toPath().relativize(resourceFile.toPath());
                    extractFile(() -> Files.newInputStream(resourceFile.toPath()), resourceFile.length(),
                            targetTempDir.toPath().resolve(relativePath).toFile());
                }
            }
        } catch (Exception e) {
            logger.log(Level.WARNING, e.getMessage(), e);
        }

        return targetTempDir;
    }

    /**
     * Copies resources from the jar file of the current thread and extract it
     * to the destination directory.
     *
     * @param jarConnection
     * @param destDir
     */
    static void copyJarResourceToDirectory(JarURLConnection jarConnection, File destDir) {
        try (JarFile jarFile = jarConnection.getJarFile()) {
            String jarConnectionEntryName = jarConnection.getEntryName();
            if (!jarConnectionEntryName.endsWith("/")) {
                jarConnectionEntryName += "/";
            }
            
            /**
             * Iterate all entries in the jar file.
             */
            for (Enumeration<JarEntry> e = jarFile.entries(); e.hasMoreElements();) {
                JarEntry jarEntry = e.nextElement();
                String jarEntryName = jarEntry.getName();

                /**
                 * Extract files only if they match the path.
                 */
                if (jarEntryName.startsWith(jarConnectionEntryName)) {
                    String filename = jarEntryName.substring(jarConnectionEntryName.length());
                    File targetFile = new File(destDir, filename);
                    if (!targetFile.toPath().normalize().startsWith(destDir.toPath().normalize())) {
                        throw new IOException("Entry is outside of the target folder: " + jarEntryName);
                    }

                    if (jarEntry.isDirectory()) {
                        targetFile.mkdirs();
                    } else {
                        extractFile(() -> jarFile.getInputStream(jarEntry), jarEntry.getSize(), targetFile);
                    }
                }
            }
        } catch (IOException e) {
            logger.log(Level.WARNING, e.getMessage(), e);
        }
    }

    /**
     * Extracts a single file and verifies that the content on disk matches its
     * source. A file already extracted with the same size is kept.
     *
     * @param source
     * @param size size of the source
     * @param targetFile
     * @throws IOException
     */
    private static void extractFile(IOSupplier<InputStream> source, long size, File targetFile) throws IOException {
        if (targetFile.isFile() && targetFile.length() == size) {
            return;
        }

        Path target = targetFile.toPath();
        Files.createDirectories(target.getParent());

        MessageDigest sourceDigest = newSha256();
        try (InputStream is = new DigestInputStream(source.get(), sourceDigest)) {
            Files.copy(is, target, StandardCopyOption.REPLACE_EXISTING);
        }

        if (!MessageDigest.isEqual(sourceDigest.digest(), computeSha256(target))) {
            Files.deleteIfExists(target);
            throw new IOException("Integrity check failed for " + target);
        }
    }

    private static byte[] computeSha256(Path file) throws IOException {
        MessageDigest digest = newSha256();
        byte[] buffer = new byte[8192];
        try (InputStream is = Files.newInputStream(file)) {
            int bytesRead;
            while ((bytesRead = is.read(buffer)) != -1) {
                digest.update(buffer, 0, bytesRead);
            }
        }
        return digest.digest();
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required on every Java platform", e);
        }
    }

    /**
     * Creates the extraction directory of this JVM and removes the ones left
     * behind by JVMs that have exited.
     *
     * @return directory path, or <code>null</code> if it could not be created
     */
    private static String createTempDir() {
        try {
            String prefix = ReliableTempCleanup.JVM_PREFIX;
            Path tempDir = Platform.isWindows()
                    ? createWindowsRestrictedTempDir(prefix)
                    : Files.createTempDirectory(prefix, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            ReliableTempCleanup.registerForCleanup(tempDir);
            ReliableTempCleanup.cleanupStaleDirectories(tempDir);
            return tempDir.toString();
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not create a secure temp directory; bundled resources will not be extracted", e);
            return null;
        }
    }

    /**
     * Creates directory atomically with the restricted ACL.
     *
     * @param prefix
     * @return
     * @throws IOException
     */
    private static Path createWindowsRestrictedTempDir(String prefix) throws IOException {
        // 1. Identify the current user running the JVM
        String currentUserName = System.getProperty("user.name");
        UserPrincipal owner = FileSystems.getDefault()
                .getUserPrincipalLookupService()
                .lookupPrincipalByName(currentUserName);

        // 2. Build an ACL entry granting full control only to the owner, inherited by child files
        AclEntry ownerFullControl = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                .build();

        // 3. Wrap the single-entry list in a FileAttribute ("acl:acl")
        // Providing an explicit ACL automatically prevents inheriting parent folder permissions
        FileAttribute<List<AclEntry>> aclAttribute = new FileAttribute<>() {
            @Override
            public String name() {
                return "acl:acl";
            }

            @Override
            public List<AclEntry> value() {
                return Collections.singletonList(ownerFullControl);
            }
        };

        // 4. Atomically create the directory with the restricted ACL
        return Files.createTempDirectory(prefix, aclAttribute);
    }
}
