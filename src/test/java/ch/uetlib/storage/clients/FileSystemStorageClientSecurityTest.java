package ch.uetlib.storage.clients;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.uetlib.storage.exception.NonRetryableStorageClientException;
import ch.uetlib.storage.output.ByteOutput;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Set;

class FileSystemStorageClientSecurityTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "../outside.txt",
                "sub/../../outside.txt",
                "..",
                ".",
                "sub/..",
                "sub/../inside.txt",
                "./inside.txt",
                "sub/./inside.txt",
                "/etc/passwd",
                "bad\0path"
            })
    void rejectsEscapingAndAbsolutePathsAcrossOperations(
            final String escapingPath, @TempDir final Path tempDir) throws IOException {
        final var baseDir = Files.createDirectories(tempDir.resolve("storage"));
        final var outsideFile = tempDir.resolve("outside.txt");
        Files.writeString(outsideFile, "secret", StandardCharsets.UTF_8);

        final var client = new FileSystemStorageClient(baseDir.toString());
        client.write(new ByteOutput("ok".getBytes(StandardCharsets.UTF_8)), "inside.txt");

        assertThrows(
                NonRetryableStorageClientException.class, () -> client.read(escapingPath).close());
        assertThrows(
                NonRetryableStorageClientException.class,
                () ->
                        client.write(
                                new ByteOutput("pwn".getBytes(StandardCharsets.UTF_8)),
                                escapingPath));
        assertThrows(
                NonRetryableStorageClientException.class,
                () -> client.copy(escapingPath, "copied.txt"));
        assertThrows(
                NonRetryableStorageClientException.class,
                () -> client.copy("inside.txt", escapingPath));
        assertThrows(
                NonRetryableStorageClientException.class, () -> client.delete(escapingPath, false));
        assertThrows(
                NonRetryableStorageClientException.class, () -> client.delete(escapingPath, true));
        assertThrows(
                NonRetryableStorageClientException.class, () -> client.list(escapingPath, false));
        assertThrows(
                NonRetryableStorageClientException.class, () -> client.list(escapingPath, true));
        assertThrows(NonRetryableStorageClientException.class, () -> client.exists(escapingPath));
        assertThrows(NonRetryableStorageClientException.class, () -> client.getUrl(escapingPath));
        assertThrows(
                NonRetryableStorageClientException.class,
                () ->
                        client.getSignedUrl(
                                escapingPath, OffsetDateTime.now(ZoneOffset.UTC).plusHours(1)));
        assertThrows(
                NonRetryableStorageClientException.class,
                () ->
                        client.getSignedUploadUrl(
                                escapingPath, OffsetDateTime.now(ZoneOffset.UTC).plusHours(1)));
        assertThrows(IllegalArgumentException.class, () -> client.fileProvider(escapingPath));

        assertEquals("secret", Files.readString(outsideFile, StandardCharsets.UTF_8));
        assertEquals(Set.of("inside.txt"), client.list("", true));
        assertEquals("ok", Files.readString(baseDir.resolve("inside.txt"), StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @ValueSource(strings = {"...", ".hidden", "..hidden", "a..b", "sub//file.", "sub/.../file"})
    void acceptsDotsThatAreNotDotSegments(final String path, @TempDir final Path tempDir)
            throws Exception {
        final var client = new FileSystemStorageClient(tempDir.toString());

        client.write(new ByteOutput("ok".getBytes(StandardCharsets.UTF_8)), path);

        assertTrue(client.exists(path));
    }

    @Test
    void rejectsSymlinksEscapingBaseDirectory(@TempDir final Path tempDir) throws IOException {
        final var baseDir = Files.createDirectories(tempDir.resolve("storage"));
        final var outsideDir = Files.createDirectories(tempDir.resolve("outside"));
        final var outsideFile = outsideDir.resolve("secret.txt");
        Files.writeString(outsideFile, "secret", StandardCharsets.UTF_8);

        Files.createSymbolicLink(baseDir.resolve("link-file"), outsideFile);
        Files.createSymbolicLink(baseDir.resolve("link-dir"), outsideDir);
        Files.createSymbolicLink(baseDir.resolve("dangling"), outsideDir.resolve("new-file.txt"));

        final var client = new FileSystemStorageClient(baseDir.toString());

        assertThrows(
                NonRetryableStorageClientException.class, () -> client.read("link-file").close());
        assertThrows(
                NonRetryableStorageClientException.class,
                () -> client.read("link-dir/secret.txt").close());
        assertThrows(
                NonRetryableStorageClientException.class,
                () ->
                        client.write(
                                new ByteOutput("pwn".getBytes(StandardCharsets.UTF_8)),
                                "link-dir/created.txt"));
        assertThrows(
                NonRetryableStorageClientException.class,
                () ->
                        client.write(
                                new ByteOutput("pwn".getBytes(StandardCharsets.UTF_8)),
                                "dangling"));
        assertThrows(
                NonRetryableStorageClientException.class,
                () -> client.delete("link-dir/secret.txt", false));
        assertThrows(IllegalArgumentException.class, () -> client.fileProvider("link-file"));

        assertTrue(Files.exists(outsideFile));
        assertFalse(Files.exists(outsideDir.resolve("created.txt")));
        assertFalse(Files.exists(outsideDir.resolve("new-file.txt")));
    }

    @Test
    void listRootDoesNotIncludeSiblingFilesMatchingBaseDirPrefix(@TempDir final Path tempDir)
            throws IOException {
        final var baseDir = Files.createDirectories(tempDir.resolve("store"));
        Files.writeString(tempDir.resolve("store-sibling.txt"), "outside", StandardCharsets.UTF_8);

        final var client = new FileSystemStorageClient(baseDir.toString());
        client.write(new ByteOutput("inside".getBytes(StandardCharsets.UTF_8)), "inside.txt");

        assertEquals(Set.of("inside.txt"), client.list("", true));
        assertEquals(Set.of("inside.txt"), client.list("", false));
    }
}
