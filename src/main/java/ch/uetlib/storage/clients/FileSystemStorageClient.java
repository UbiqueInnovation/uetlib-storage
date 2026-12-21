package ch.uetlib.storage.clients;

import ch.uetlib.core.io.FileProvider;
import ch.uetlib.storage.CopyOptions;
import ch.uetlib.storage.OutputMetaData;
import ch.uetlib.storage.StorageClient;
import ch.uetlib.storage.exception.NonRetryableStorageClientException;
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
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.MessageFormat;
import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@SuppressWarnings("unused")
public class FileSystemStorageClient implements StorageClient {

    private static final Logger logger = LoggerFactory.getLogger(FileSystemStorageClient.class);
    private static final int MAX_SYMLINK_DEPTH = 40;

    private final String basePath;
    private final Path normalizedBasePath;
    private final boolean writeUncompressed;

    public FileSystemStorageClient(final String basePath) {
        this(basePath, true);
    }

    public FileSystemStorageClient(final String basePath, final boolean writeUncompressed) {
        this.basePath = basePath;
        this.normalizedBasePath = Path.of(basePath).toAbsolutePath().normalize();
        this.writeUncompressed = writeUncompressed;
    }

    private static String nonRecursiveMatch(final String queryPath, final String relativePath) {
        final var subPath = relativePath.substring(queryPath.length());
        if (!subPath.contains("/")) {
            return relativePath;
        }
        return queryPath + subPath.substring(0, subPath.indexOf('/')) + "/";
    }

    private Collection<File> listFilesWithPrefix(final Path completePath) {
        if (completePath.equals(normalizedBasePath)) {
            return List.of();
        }
        final var directory = Objects.requireNonNull(completePath.getParent());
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
        try {
            return FileProvider.of(getCompletePath(path).toFile());
        } catch (final NonRetryableStorageClientException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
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
        final var completePath = getCompletePath(path);
        final var existing = list(path, true);
        var anyDeleted = false;
        for (final var pathToDelete : existing) {
            final var completePathToDelete = getCompletePath(pathToDelete);
            anyDeleted |= FileUtils.deleteQuietly(completePathToDelete.toFile());
            final var parent = completePathToDelete.getParent();
            if (parent != null) {
                deleteEmptyParentDirectories(parent);
            }
        }
        deleteEmptyParentDirectories(completePath);
        return anyDeleted;
    }

    private boolean deleteNonRecursive(final String path) throws StorageClientException {
        final var completePath = getCompletePath(path);
        final var existing = list(path, true);

        if (existing.stream().anyMatch(object -> !object.equals(path))) {
            throw StorageClientException.of(
                    MessageFormat.format(
                            "cannot delete non-empty directory. [path={0}, recursive=false]", path),
                    new DirectoryNotEmptyException(path));
        }

        if (completePath.equals(normalizedBasePath)) {
            return false;
        }

        logger.trace("deleting from {} (complete path {})", path, completePath);

        try {
            final var deleted = Files.deleteIfExists(completePath);
            deleteEmptyParentDirectories(completePath);
            return deleted;
        } catch (final IOException e) {
            throw StorageClientException.of(
                    MessageFormat.format("failed to delete for [path={0}, recursive=false]", path),
                    e);
        }
    }

    // Delete empty directories, at "completePath" or parents thereof, without deleting basePath.
    private void deleteEmptyParentDirectories(final Path completePath) {
        var current = completePath;
        while (current != null
                && current.startsWith(normalizedBasePath)
                && !current.equals(normalizedBasePath)) {
            final var currentFile = current.toFile();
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
        final var completePath = getCompletePath(path);
        logger.trace("listing files from {} (complete path {})", path, completePath);
        final var files =
                FileUtils.listFiles(
                        completePath.toFile(), TrueFileFilter.TRUE, DirectoryFileFilter.DIRECTORY);
        final var prefixMatches = listFilesWithPrefix(completePath);
        final var matches = Stream.concat(files.stream(), prefixMatches.stream());
        final var relativePaths = mapToRelativePaths(matches);
        if (!recursive) {
            return relativePaths
                    .map(p -> nonRecursiveMatch(path, p))
                    .collect(Collectors.toUnmodifiableSet());
        }
        return relativePaths.collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public boolean exists(final String path) throws StorageClientException {
        return !list(path, true).isEmpty();
    }

    private Stream<String> mapToRelativePaths(final Stream<File> stream) {
        final var baseUri = normalizedBasePath.toUri();
        return stream.map(file -> baseUri.relativize(file.toURI()).getPath())
                .filter(StringUtils::isNotBlank);
    }

    @Override
    public String getSignedUrl(final String path, final OffsetDateTime expiry)
            throws StorageClientException {
        return getUrl(path);
    }

    @Override
    public String getSignedUploadUrl(final String path, final OffsetDateTime expiry)
            throws StorageClientException {
        return getUrl(path);
    }

    @Override
    public String getUrl(final String path) throws StorageClientException {
        return getCompletePath(path).toUri().toString();
    }

    private Path getCompletePath(final String path) throws NonRetryableStorageClientException {
        final Path relativePath;
        try {
            relativePath = Path.of(path);
        } catch (final InvalidPathException e) {
            throw new NonRetryableStorageClientException(
                    MessageFormat.format("Invalid storage path [path={0}]", path), e);
        }
        if (relativePath.isAbsolute()) {
            throw new NonRetryableStorageClientException(
                    MessageFormat.format("Storage path must be relative [path={0}]", path),
                    new IllegalArgumentException(path));
        }
        // Check before normalizing, which would silently collapse segments such as "a/../b".
        PathUtils.checkNoDotSegments(path.replace(File.separatorChar, '/'));
        final var resolved = normalizedBasePath.resolve(relativePath).normalize();
        if (!resolved.startsWith(normalizedBasePath)) {
            throw new NonRetryableStorageClientException(
                    MessageFormat.format("Storage path escapes base directory [path={0}]", path),
                    new IllegalArgumentException(path));
        }
        ensureWithinRealBase(resolved, path);
        return resolved;
    }

    private void ensureWithinRealBase(final Path resolved, final String originalPath)
            throws NonRetryableStorageClientException {
        try {
            final var realBase = canonicalize(normalizedBasePath, 0);
            final var realResolved = canonicalize(resolved, 0);
            if (!realResolved.startsWith(realBase)) {
                throw new NonRetryableStorageClientException(
                        MessageFormat.format(
                                "Storage path escapes base directory via symbolic link [path={0}]",
                                originalPath),
                        new IllegalArgumentException(originalPath));
            }
        } catch (final IOException e) {
            throw new NonRetryableStorageClientException(
                    MessageFormat.format("Failed to resolve storage path [path={0}]", originalPath),
                    e);
        }
    }

    private static Path canonicalize(final Path target, final int depth) throws IOException {
        if (depth > MAX_SYMLINK_DEPTH) {
            throw new IOException("Too many levels of symbolic links: " + target);
        }
        final var remainder = new ArrayDeque<Path>();
        var current = target.toAbsolutePath().normalize();
        while (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
            final var fileName = current.getFileName();
            final var parent = current.getParent();
            if (fileName == null || parent == null) {
                return target.toAbsolutePath().normalize();
            }
            remainder.push(fileName);
            current = parent;
        }
        Path canonical;
        if (Files.isSymbolicLink(current) && !Files.exists(current)) {
            final var linkTarget = Files.readSymbolicLink(current);
            final var parent = current.getParent();
            final var resolvedLink =
                    (parent != null ? canonicalize(parent, depth + 1) : current)
                            .resolve(linkTarget)
                            .normalize();
            canonical = canonicalize(resolvedLink, depth + 1);
        } else {
            canonical = current.toRealPath();
        }
        while (!remainder.isEmpty()) {
            canonical = canonical.resolve(remainder.pop());
        }
        return canonical.normalize();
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
