package ch.uetlib.storage.clients;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.uetlib.storage.exception.NonRetryableStorageClientException;
import ch.uetlib.storage.output.ByteOutput;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;

class FileSystemStorageClientTest {

    private static ByteOutput bytes(final String content) {
        return new ByteOutput(content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void trailingSlashDoesNotMatchOrDeleteSiblingFiles(@TempDir final Path baseDir)
            throws Exception {
        final var client = new FileSystemStorageClient(baseDir.toString());
        client.write(bytes("inside"), "a/inside.txt");
        client.write(bytes("deep"), "a/nested/deep.txt");
        client.write(bytes("sibling"), "ab.txt");
        client.write(bytes("sibling-dir"), "ab/sibling.txt");

        assertThat(client.list("a/", false)).containsExactlyInAnyOrder("a/inside.txt", "a/nested/");
        assertThat(client.list("a/", true))
                .containsExactlyInAnyOrder("a/inside.txt", "a/nested/deep.txt");

        final var nonRecursiveError =
                assertThrows(
                        NonRetryableStorageClientException.class, () -> client.delete("a/", false));
        assertThat(nonRecursiveError).hasCauseInstanceOf(DirectoryNotEmptyException.class);

        assertTrue(client.delete("a/", true));
        assertFalse(client.exists("a/"));
        assertThat(client.list("a/", true)).isEmpty();
        assertFalse(Files.exists(baseDir.resolve("a")));

        assertTrue(client.exists("ab.txt"));
        assertTrue(client.exists("ab/sibling.txt"));
        assertFalse(client.delete("a/", false));
        assertFalse(client.delete("a/", true));
        assertTrue(client.exists("ab.txt"));
    }

    @Test
    void prefixStorageClientDoesNotLeakIntoSiblingKeys(@TempDir final Path baseDir)
            throws Exception {
        final var fsClient = new FileSystemStorageClient(baseDir.toString());
        fsClient.write(bytes("tenant-data"), "tenant/file.txt");
        fsClient.write(bytes("other-file"), "tenant-other.txt");
        fsClient.write(bytes("other-dir"), "tenant-other/secret.txt");

        final var tenantClient = new PrefixStorageClient("tenant", fsClient);

        assertThat(tenantClient.list("")).containsExactly("file.txt");
        assertThat(tenantClient.list(true)).containsExactly("file.txt");
        assertTrue(tenantClient.exists(""));

        assertTrue(tenantClient.delete("", true));
        assertFalse(tenantClient.exists(""));
        assertThat(tenantClient.list("")).isEmpty();
        assertFalse(tenantClient.delete("", false));

        assertTrue(fsClient.exists("tenant-other.txt"));
        assertTrue(fsClient.exists("tenant-other/secret.txt"));
    }

    @Test
    void rootOperationsDoNotMatchBasePathSiblingsOrDeleteBasePath(@TempDir final Path parentDir)
            throws Exception {
        final var storeDir = Files.createDirectory(parentDir.resolve("store"));
        final var siblingFile = Files.writeString(parentDir.resolve("store-sibling.txt"), "keep");
        final var client = new FileSystemStorageClient(storeDir.toString());

        client.write(bytes("root"), "inside.txt");
        client.write(bytes("nested"), "dir/nested.txt");

        assertThat(client.list("", false)).containsExactlyInAnyOrder("inside.txt", "dir/");
        assertThat(client.list("", true)).containsExactlyInAnyOrder("inside.txt", "dir/nested.txt");
        assertThat(client.list("/", false)).containsExactlyInAnyOrder("inside.txt", "dir/");
        assertThat(client.list("///", true))
                .containsExactlyInAnyOrder("inside.txt", "dir/nested.txt");

        final var nonRecursiveError =
                assertThrows(
                        NonRetryableStorageClientException.class, () -> client.delete("", false));
        assertThat(nonRecursiveError).hasCauseInstanceOf(DirectoryNotEmptyException.class);

        assertTrue(client.delete("", true));
        assertThat(client.list("", true)).isEmpty();
        assertFalse(client.delete("", false));
        assertTrue(Files.isDirectory(storeDir));
        assertTrue(Files.exists(siblingFile));
    }

    @Test
    void repeatedAndLeadingSlashesAreNormalized(@TempDir final Path baseDir) throws Exception {
        final var client = new FileSystemStorageClient(baseDir.toString());
        client.write(bytes("b"), "a/b");
        client.write(bytes("c"), "a/dir/c.txt");
        client.write(bytes("d"), "a/dir/sub/d.txt");

        assertThat(client.list("a//b", false)).containsExactly("a/b");
        assertThat(client.list("a//b", true)).containsExactly("a/b");
        assertThat(client.list("/a//b", false)).containsExactly("a/b");
        assertThat(client.list("a//dir", false)).containsExactly("a/dir/");
        assertThat(client.list("a//dir/", false))
                .containsExactlyInAnyOrder("a/dir/c.txt", "a/dir/sub/");
        assertThat(client.list("a//dir//", false))
                .containsExactlyInAnyOrder("a/dir/c.txt", "a/dir/sub/");
        assertThat(client.list("a//dir//", true))
                .containsExactlyInAnyOrder("a/dir/c.txt", "a/dir/sub/d.txt");

        assertTrue(client.delete("a//b", false));
        assertFalse(client.exists("a/b"));

        final var nonRecursiveError =
                assertThrows(
                        NonRetryableStorageClientException.class,
                        () -> client.delete("a//dir", false));
        assertThat(nonRecursiveError).hasCauseInstanceOf(DirectoryNotEmptyException.class);

        assertTrue(client.delete("a//dir//", true));
        assertFalse(client.exists("a/dir/"));
    }

    @Test
    void trailingSlashOrChildPathOnRegularFileDoesNotMatchOrDeleteFile(@TempDir final Path baseDir)
            throws Exception {
        final var client = new FileSystemStorageClient(baseDir.toString());
        client.write(bytes("content"), "f.txt");

        assertThat(client.list("f.txt/", false)).isEmpty();
        assertThat(client.list("f.txt/", true)).isEmpty();
        assertFalse(client.exists("f.txt/"));
        assertFalse(client.delete("f.txt/", false));
        assertFalse(client.delete("f.txt/", true));

        assertThat(client.list("f.txt/f", false)).isEmpty();
        assertThat(client.list("f.txt/f", true)).isEmpty();
        assertFalse(client.exists("f.txt/f"));
        assertFalse(client.delete("f.txt/f", true));

        assertTrue(client.exists("f.txt"));
    }

    @Test
    void nonTrailingSlashPrefixStillMatchesSiblings(@TempDir final Path baseDir) throws Exception {
        final var client = new FileSystemStorageClient(baseDir.toString());
        client.write(bytes("inside"), "a/inside.txt");
        client.write(bytes("sibling"), "ab.txt");

        assertThat(client.list("a", false)).containsExactlyInAnyOrder("a/", "ab.txt");
        assertThat(client.list("a", true)).containsExactlyInAnyOrder("a/inside.txt", "ab.txt");

        final var nonRecursiveError =
                assertThrows(
                        NonRetryableStorageClientException.class, () -> client.delete("a", false));
        assertThat(nonRecursiveError).hasCauseInstanceOf(DirectoryNotEmptyException.class);

        assertTrue(client.delete("a", true));
        assertFalse(client.exists("a/inside.txt"));
        assertFalse(client.exists("ab.txt"));
    }
}
