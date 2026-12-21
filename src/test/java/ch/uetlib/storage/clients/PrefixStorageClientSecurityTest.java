package ch.uetlib.storage.clients;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import ch.uetlib.storage.StorageClient;
import ch.uetlib.storage.exception.NonRetryableStorageClientException;
import ch.uetlib.storage.output.ByteOutput;
import ch.uetlib.storage.output.OutputWithPath;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

class PrefixStorageClientSecurityTest {

    @ParameterizedTest
    @ValueSource(strings = {"..", ".", "../other", "a/../b", "a/..", "./a", "a/./b"})
    void rejectsDotSegmentsBeforeCallingDelegate(final String path) {
        final var delegate = mock(StorageClient.class);
        final var client = new PrefixStorageClient("tenant", delegate);
        final var output = new ByteOutput("pwn".getBytes(StandardCharsets.UTF_8));
        final var outputs =
                List.of(new OutputWithPath(output, "valid"), new OutputWithPath(output, path));
        final var expiry = OffsetDateTime.now(ZoneOffset.UTC).plusHours(1);

        assertThrows(NonRetryableStorageClientException.class, () -> client.read(path).close());
        assertThrows(NonRetryableStorageClientException.class, () -> client.write(output, path));
        assertThrows(NonRetryableStorageClientException.class, () -> client.write(outputs, null));
        assertThrows(NonRetryableStorageClientException.class, () -> client.copy(path, "target"));
        assertThrows(NonRetryableStorageClientException.class, () -> client.copy("source", path));
        assertThrows(NonRetryableStorageClientException.class, () -> client.delete(path, false));
        assertThrows(NonRetryableStorageClientException.class, () -> client.delete(path, true));
        assertThrows(NonRetryableStorageClientException.class, () -> client.list(path, false));
        assertThrows(NonRetryableStorageClientException.class, () -> client.list(path, true));
        assertThrows(NonRetryableStorageClientException.class, () -> client.exists(path));
        assertThrows(NonRetryableStorageClientException.class, () -> client.getUrl(path));
        assertThrows(
                NonRetryableStorageClientException.class, () -> client.getSignedUrl(path, expiry));
        assertThrows(
                NonRetryableStorageClientException.class,
                () -> client.getSignedUploadUrl(path, expiry));
        assertThrows(IllegalArgumentException.class, () -> client.fileProvider(path));
        assertThrows(IllegalArgumentException.class, () -> client.prefixedPath(path));

        verifyNoInteractions(delegate);
    }

    @ParameterizedTest
    @ValueSource(strings = {"..", ".", "../other", "a/../b", "./a", "a/./b"})
    void rejectsDotSegmentsInPrefix(final String prefix) {
        final var delegate = mock(StorageClient.class);

        assertThrows(
                IllegalArgumentException.class, () -> new PrefixStorageClient(prefix, delegate));
    }
}
