package ch.uetlib.storage.clients;

import ch.uetlib.core.io.FileProvider;
import ch.uetlib.core.utils.StringUtils;
import ch.uetlib.storage.CopyOptions;
import ch.uetlib.storage.OutputMetaData;
import ch.uetlib.storage.StorageClient;
import ch.uetlib.storage.exception.NonRetryableStorageClientException;
import ch.uetlib.storage.exception.StorageClientException;
import ch.uetlib.storage.output.Output;
import ch.uetlib.storage.output.OutputWithPath;
import ch.uetlib.storage.utils.CopyUtils;
import ch.uetlib.storage.utils.PathUtils;

import org.apache.commons.lang3.builder.ToStringBuilder;
import org.apache.commons.lang3.builder.ToStringStyle;
import org.jetbrains.annotations.Nullable;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Objects;

public class PrefixStorageClient implements StorageClient {

    private final String pathPrefix;
    private final StorageClient storageClient;

    public PrefixStorageClient(final String pathPrefix, final StorageClient storageClient) {
        StringUtils.requireNonBlank(pathPrefix, "Path prefix must not be blank.");
        if (pathPrefix.startsWith("/")) {
            throw new IllegalArgumentException("Path prefix must not start with '/'");
        }
        if (PathUtils.hasDotSegment(pathPrefix)) {
            throw new IllegalArgumentException("Path prefix must not contain '.' or '..' segments");
        }
        if (storageClient instanceof final PrefixStorageClient prefixStorageClient) {
            this.pathPrefix = normalizePrefix(pathPrefix + prefixStorageClient.pathPrefix);
            this.storageClient = prefixStorageClient.storageClient;
        } else {
            this.pathPrefix = normalizePrefix(pathPrefix);
            this.storageClient = storageClient;
        }
    }

    private static String normalizePrefix(final String pathPrefix) {
        final var clean = Path.of(pathPrefix).normalize().toString();
        return clean + "/";
    }

    StorageClient delegate() {
        return storageClient;
    }

    @Override
    public StorageClient withoutRetry() {
        return new PrefixStorageClient(pathPrefix, storageClient.withoutRetry());
    }

    @Override
    public void copy(
            final String sourcePath, final String destinationPath, final CopyOptions options)
            throws StorageClientException {
        CopyUtils.checkPaths(sourcePath, destinationPath);
        storageClient.copy(
                checkedPrefixedPath(sourcePath), checkedPrefixedPath(destinationPath), options);
    }

    @Override
    public void write(
            final Output output, final String path, @Nullable final OutputMetaData outputMetaData)
            throws StorageClientException {
        storageClient.write(output, checkedPrefixedPath(path), outputMetaData);
    }

    @Override
    public void write(
            final Collection<OutputWithPath> outputs, @Nullable final OutputMetaData outputMetaData)
            throws StorageClientException {
        for (final var outputWithPath : outputs) {
            PathUtils.checkNoDotSegments(outputWithPath.path());
        }
        storageClient.write(outputs.stream().map(this::prefixOutputPath).toList(), outputMetaData);
    }

    @Override
    public InputStream read(final String path, final boolean doUncompressIfNeeded)
            throws StorageClientException {
        return storageClient.read(checkedPrefixedPath(path), doUncompressIfNeeded);
    }

    @Override
    public FileProvider fileProvider(final String path) {
        return storageClient.fileProvider(prefixedPath(path));
    }

    @Override
    public boolean delete(final String path, final boolean recursive)
            throws StorageClientException {
        return storageClient.delete(checkedPrefixedPath(path), recursive);
    }

    @Override
    public Collection<String> list(final String path, final boolean recursive)
            throws StorageClientException {
        return storageClient.list(checkedPrefixedPath(path), recursive).stream()
                .map(this::stripPrefix)
                .toList();
    }

    @Override
    public boolean exists(final String path) throws StorageClientException {
        return storageClient.exists(checkedPrefixedPath(path));
    }

    @Override
    public String getSignedUrl(final String path, final OffsetDateTime expiry)
            throws StorageClientException {
        return storageClient.getSignedUrl(checkedPrefixedPath(path), expiry);
    }

    @Override
    public String getSignedUploadUrl(final String path, final OffsetDateTime expiry)
            throws StorageClientException {
        return storageClient.getSignedUploadUrl(checkedPrefixedPath(path), expiry);
    }

    @Override
    public String getUrl(final String path) throws StorageClientException {
        return storageClient.getUrl(checkedPrefixedPath(path));
    }

    private OutputWithPath prefixOutputPath(final OutputWithPath outputWithPath) {
        return new OutputWithPath(outputWithPath.output(), prefixedPath(outputWithPath.path()));
    }

    /**
     * @throws IllegalArgumentException if the path contains "." or ".." segments, which could leave
     *     the prefix
     */
    public String prefixedPath(final String path) {
        if (PathUtils.hasDotSegment(path)) {
            throw new IllegalArgumentException(
                    "Storage path must not contain '.' or '..' segments: " + path);
        }
        return pathPrefix + path;
    }

    private String checkedPrefixedPath(final String path)
            throws NonRetryableStorageClientException {
        PathUtils.checkNoDotSegments(path);
        return prefixedPath(path);
    }

    private String stripPrefix(final String path) {
        if (!Objects.requireNonNull(path).startsWith(pathPrefix)) {
            throw new IllegalStateException(
                    "Path must start with " + pathPrefix + ". Got " + path + ".");
        }
        return path.substring(pathPrefix.length());
    }

    @Override
    public String toString() {
        return new ToStringBuilder(this, ToStringStyle.SHORT_PREFIX_STYLE)
                .append("pathPrefix", pathPrefix)
                .append("storageClient", storageClient)
                .toString();
    }
}
