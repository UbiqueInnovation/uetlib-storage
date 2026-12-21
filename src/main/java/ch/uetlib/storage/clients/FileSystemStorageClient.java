package ch.uetlib.storage.clients;

import ch.uetlib.core.io.FileProvider;
import ch.uetlib.storage.CopyOptions;
import ch.uetlib.storage.OutputMetaData;
import ch.uetlib.storage.StorageClient;
import ch.uetlib.storage.exception.StorageClientException;
import ch.uetlib.storage.output.Output;
import ch.uetlib.storage.output.OutputWithPath;
import ch.uetlib.storage.utils.CompressionUtils;
import ch.uetlib.storage.utils.CopyUtils;
import ch.uetlib.storage.utils.PathUtils;

import org.apache.commons.io.FileUtils;
import org.apache.commons.io.filefilter.DirectoryFileFilter;
import org.apache.commons.io.filefilter.PrefixFileFilter;
import org.apache.commons.io.filefilter.TrueFileFilter;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.builder.ToStringBuilder;
import org.apache.commons.lang3.builder.ToStringStyle;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.MessageFormat;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@SuppressWarnings("unused")
public class FileSystemStorageClient implements StorageClient {

    private static final Logger logger = LoggerFactory.getLogger(FileSystemStorageClient.class);

    private final String basePath;
    private final boolean writeUncompressed;

    public FileSystemStorageClient(final String basePath) {
        this(basePath, true);
    }

    public FileSystemStorageClient(final String basePath, final boolean writeUncompressed) {
        this.basePath = basePath;
        this.writeUncompressed = writeUncompressed;
    }

    private static String normalizeQueryPath(final String path) {
        final var normalized = new StringBuilder(path.length());
        var previousSlash = false;
        for (int i = 0; i < path.length(); i++) {
            final var ch = path.charAt(i);
            if (ch == '/') {
                if (!previousSlash && !normalized.isEmpty()) {
                    normalized.append('/');
                }
                previousSlash = true;
            } else {
                normalized.append(ch);
                previousSlash = false;
            }
        }
        return normalized.toString();
    }

    private static boolean shouldMatchPrefix(final String normalizedPath) {
        return !normalizedPath.isEmpty() && !normalizedPath.endsWith("/");
    }

    private static String nonRecursiveMatch(final String queryPath, final String relativePath) {
        final var subPath = relativePath.substring(queryPath.length());
        if (!subPath.contains("/")) {
            return relativePath;
        }
        return queryPath + subPath.substring(0, subPath.indexOf('/')) + "/";
    }

    private static Collection<File> listFilesWithPrefix(final Path completePath) {
        final var directory = completePath.getParent();
        if (directory == null || !Files.isDirectory(directory)) {
            return List.of();
        }
        final var prefix = completePath.getFileName().toString();
        return FileUtils.listFiles(directory.toFile(), new PrefixFileFilter(prefix), null);
    }

    private static boolean isGzipFile(final Path path) {
        try (final InputStream inputStream = new FileInputStream(path.toFile())) {
            final var header = new byte[2];
            final var bytesRead = inputStream.read(header);
            // See https://en.wikipedia.org/wiki/Gzip
            // The header of gzip always starts with the magic number 1f 8b
            return bytesRead == 2 && header[0] == (byte) 0x1F && header[1] == (byte) 0x8B;
        } catch (final IOException e) {
            return false;
        }
    }

    @Override
    public void copy(
            final String sourcePath, final String destinationPath, final CopyOptions options)
            throws StorageClientException {
        CopyUtils.checkPaths(sourcePath, destinationPath);
        final long deadline = System.nanoTime() + options.timeout().toNanos();
        final var source = getCompletePath(sourcePath).toAbsolutePath().normalize();
        final var destination = getCompletePath(destinationPath).toAbsolutePath().normalize();
        try {
            if (source.equals(destination)
                    || (Files.exists(destination) && Files.isSameFile(source, destination))) {
                throw new IOException("Copy source and destination refer to the same file");
            }
            if (!Files.isRegularFile(source)) {
                throw new FileNotFoundException("Copy source is not a regular file: " + sourcePath);
            }
            CopyUtils.remaining(deadline);
            Files.createDirectories(Objects.requireNonNull(destination.getParent()));
            Files.copy(
                    source,
                    destination,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.COPY_ATTRIBUTES);
            CopyUtils.remaining(deadline);
        } catch (final IOException | RuntimeException e) {
            throw CopyUtils.failure("Filesystem copy failed", e);
        }
    }

    @Override
    public void write(
            final Output output, final String path, @Nullable final OutputMetaData outputMetaData)
            throws StorageClientException {
        PathUtils.checkWritablePath(path);
        final var completePath = getCompletePath(path);
        final var file = new File(completePath.toUri());
        final var parent = file.getParentFile();
        if (!parent.exists()) {
            synchronized (this) {
                if (!parent.exists()) {
                    logger.info("Creating parent directory {}", parent);
                    final var createdDir = parent.mkdirs();
                    if (!createdDir) {
                        throw StorageClientException.of(
                                "Could not create directory for path " + parent,
                                new FileNotFoundException());
                    }
                }
            }
        }
        logger.trace("writing output to {} (complete path {})", path, completePath);
        try (final var outputStream = new FileOutputStream(file)) {
            if (writeUncompressed) {
                output.uncompressed().write(outputStream);
            } else {
                output.write(outputStream);
            }
        } catch (final IOException e) {
            throw StorageClientException.of(
                    MessageFormat.format("failed to write for [path={0}]", path), e);
        }
    }

    @Override
    public void write(
            final Collection<OutputWithPath> outputs, @Nullable final OutputMetaData outputMetaData)
            throws StorageClientException {
        for (final var outputWithPath : outputs) {
            write(outputWithPath.output(), outputWithPath.path(), outputMetaData);
        }
    }

    @Override
    @SuppressWarnings("java:S2095")
    public InputStream read(final String path, final boolean doUncompressIfNeeded)
            throws StorageClientException {
        final var completePath = getCompletePath(path);
        final var file = new File(completePath.toUri());
        logger.trace("reading input from {} (complete path {})", path, completePath);

        try {
            final var fileInputStream = new FileInputStream(file);

            if (doUncompressIfNeeded) {
                final var contentEncoding = isGzipFile(completePath) ? "gzip" : null;
                return CompressionUtils.tryToUncompress(fileInputStream, contentEncoding, path);
            }

            return fileInputStream;
        } catch (final IOException e) {
            throw StorageClientException.of(MessageFormat.format("failed to read {0}", file), e);
        }
    }

    @Override
    public FileProvider fileProvider(final String path) {
        return FileProvider.of(getCompletePath(path).toFile());
    }

    @Override
    public boolean delete(final String path, final boolean recursive)
            throws StorageClientException {
        if (recursive) {
            return deleteRecursive(path);
        }
        return deleteNonRecursive(path);
    }

    private boolean deleteRecursive(final String path) throws StorageClientException {
        final var normalizedPath = normalizeQueryPath(path);
        final var existing = list(normalizedPath, true);
        var anyDeleted = false;
        for (final var pathToDelete : existing) {
            final var deleted = FileUtils.deleteQuietly(getCompletePath(pathToDelete).toFile());
            anyDeleted |= deleted;
            if (deleted) {
                deleteEmptyParentDirectories(pathToDelete);
            }
        }
        deleteEmptyParentDirectories(normalizedPath);
        return anyDeleted;
    }

    private boolean deleteNonRecursive(final String path) throws StorageClientException {
        final var normalizedPath = normalizeQueryPath(path);
        final var existing = list(normalizedPath, true);

        if (existing.stream().anyMatch(object -> !object.equals(normalizedPath))) {
            throw StorageClientException.of(
                    MessageFormat.format(
                            "cannot delete non-empty directory. [path={0}, recursive=false]", path),
                    new DirectoryNotEmptyException(path));
        }

        if (existing.isEmpty()) {
            return false;
        }

        final var completePath = getCompletePath(normalizedPath);
        logger.trace("deleting from {} (complete path {})", path, completePath);

        try {
            final var deleted = Files.deleteIfExists(completePath);
            deleteEmptyParentDirectories(normalizedPath);
            return deleted;
        } catch (final IOException e) {
            throw StorageClientException.of(
                    MessageFormat.format("failed to delete for [path={0}, recursive=false]", path),
                    e);
        }
    }

    // Delete empty directories, at "path" or parents thereof, without deleting basePath itself.
    private void deleteEmptyParentDirectories(final String path) {
        if (path.isEmpty()) {
            return;
        }
        final var base = Path.of(basePath);
        var current = Path.of(path);
        while (current != null) {
            final var currentFile = base.resolve(current).toFile();
            if (isEmptyDirectory(currentFile)) {
                currentFile.delete();
            } else if (currentFile.exists()) {
                // none of the parents can be empty directories.
                break;
            }
            current = current.getParent();
        }
    }

    private boolean isEmptyDirectory(final File file) {
        try {
            return file.isDirectory() && FileUtils.isEmptyDirectory(file);
        } catch (final IOException e) {
            return false;
        }
    }

    @Override
    public Collection<String> list(final String path, final boolean recursive)
            throws StorageClientException {
        final var normalizedPath = normalizeQueryPath(path);
        final var completePath = getCompletePath(normalizedPath);
        logger.trace("listing files from {} (complete path {})", path, completePath);
        final Collection<File> files =
                Files.isDirectory(completePath)
                        ? FileUtils.listFiles(
                                completePath.toFile(),
                                TrueFileFilter.TRUE,
                                DirectoryFileFilter.DIRECTORY)
                        : List.of();
        final Collection<File> prefixMatches =
                shouldMatchPrefix(normalizedPath) ? listFilesWithPrefix(completePath) : List.of();
        final var matches = Stream.concat(files.stream(), prefixMatches.stream());
        final var relativePaths = mapToRelativePaths(matches);
        if (!recursive) {
            return relativePaths
                    .map(p -> nonRecursiveMatch(normalizedPath, p))
                    .collect(Collectors.toUnmodifiableSet());
        }
        return relativePaths.collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public boolean exists(final String path) throws StorageClientException {
        return !list(path, true).isEmpty();
    }

    private Stream<String> mapToRelativePaths(final Stream<File> stream) {
        final var baseUri = Path.of(basePath).toUri();
        return stream.map(file -> baseUri.relativize(file.toURI()).getPath())
                .filter(StringUtils::isNotBlank);
    }

    @Override
    public String getSignedUrl(final String path, final OffsetDateTime expiry) {
        return getUrl(path);
    }

    @Override
    public String getSignedUploadUrl(final String path, final OffsetDateTime expiry) {
        return getUrl(path);
    }

    @Override
    public String getUrl(final String path) {
        return getCompletePath(path).toUri().toString();
    }

    private Path getCompletePath(final String path) {
        return Path.of(basePath, path);
    }

    public String basePath() {
        return basePath;
    }

    @Override
    public String toString() {
        return new ToStringBuilder(this, ToStringStyle.SHORT_PREFIX_STYLE)
                .append("basePath", basePath)
                .append("writeUncompressed", writeUncompressed)
                .toString();
    }
}
