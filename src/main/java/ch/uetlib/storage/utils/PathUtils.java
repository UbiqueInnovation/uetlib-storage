package ch.uetlib.storage.utils;

import ch.uetlib.storage.exception.NonRetryableStorageClientException;

import org.apache.commons.lang3.StringUtils;

import java.text.MessageFormat;
import java.util.Arrays;

/** Shared validation of object paths. */
public final class PathUtils {
    private PathUtils() {}

    /** Whether any "/"-separated segment of the path is "." or "..". */
    public static boolean hasDotSegment(final String path) {
        return Arrays.stream(StringUtils.split(path, '/'))
                .anyMatch(segment -> ".".equals(segment) || "..".equals(segment));
    }

    public static void checkNoDotSegments(final String path)
            throws NonRetryableStorageClientException {
        if (hasDotSegment(path)) {
            throw new NonRetryableStorageClientException(
                    MessageFormat.format(
                            "Storage path must not contain \".\" or \"..\" segments [path={0}]",
                            path),
                    new IllegalArgumentException(path));
        }
    }

    /**
     * Paths ending in "/" denote directories (prefixes). Writing objects with such keys is not
     * supported, as not all implementations (e.g. the file system) can represent them.
     */
    public static void checkWritablePath(final String path)
            throws NonRetryableStorageClientException {
        if (path.isEmpty() || path.endsWith("/")) {
            throw new NonRetryableStorageClientException(
                    MessageFormat.format(
                            "cannot write to an empty path or a path ending in \"/\" [path={0}]",
                            path),
                    new IllegalArgumentException(path));
        }
    }
}
