package ch.uetlib.storage.clients;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.uetlib.core.utils.InputStreamUtils;
import ch.uetlib.storage.output.ByteOutput;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

class PrefixStorageClientTest {

    private static ByteOutput bytes(final String content) {
        return new ByteOutput(content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void nestedPrefixClientScopesUnderWrappedPrefix(@TempDir final Path baseDir) throws Exception {
        final var fsClient = new FileSystemStorageClient(baseDir.toString());
        final var tenantClient = new PrefixStorageClient("tenant", fsClient);
        final var subClient = new PrefixStorageClient("sub", tenantClient);

        assertEquals("tenant/sub/file.txt", subClient.prefixedPath("file.txt"));

        subClient.write(bytes("scoped"), "file.txt");

        assertTrue(fsClient.exists("tenant/sub/file.txt"));
        assertFalse(fsClient.exists("subtenant/file.txt"));
        assertTrue(tenantClient.exists("sub/file.txt"));
        assertTrue(subClient.exists("file.txt"));

        assertThat(fsClient.list(true)).containsExactly("tenant/sub/file.txt");
        assertThat(tenantClient.list(true)).containsExactly("sub/file.txt");
        assertThat(subClient.list(true)).containsExactly("file.txt");

        final var read =
                new String(
                        InputStreamUtils.readBytesAndClose(subClient.read("file.txt")),
                        StandardCharsets.UTF_8);
        assertEquals("scoped", read);

        assertTrue(subClient.delete("file.txt", false));
        assertFalse(fsClient.exists("tenant/sub/file.txt"));
    }

    @Test
    void multiLevelNestingPreservesOrderAndNormalizesSlashes(@TempDir final Path baseDir) {
        final var fsClient = new FileSystemStorageClient(baseDir.toString());
        final var level1 = new PrefixStorageClient("a//x", fsClient);
        final var level2 = new PrefixStorageClient("b/", level1);
        final var level3 = new PrefixStorageClient("c", level2);

        assertEquals("a/x/b/c/file.txt", level3.prefixedPath("file.txt"));
    }

    @Test
    void withoutRetryPreservesNestedPrefixOrder(@TempDir final Path baseDir) throws Exception {
        final var fsClient = new FileSystemStorageClient(baseDir.toString());
        final var tenantClient = new PrefixStorageClient("tenant", fsClient);
        final var subClient = new PrefixStorageClient("sub", tenantClient.retryable());
        final var unwrapped = subClient.withoutRetry();

        subClient.write(bytes("hello"), "item.txt");

        assertTrue(fsClient.exists("tenant/sub/item.txt"));
        assertTrue(unwrapped.exists("item.txt"));
        assertThat(unwrapped.list(true)).containsExactly("item.txt");
    }
}
