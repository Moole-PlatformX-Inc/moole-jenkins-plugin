package io.jenkins.plugins.moole.api;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.FilePath;
import hudson.remoting.VirtualChannel;
import io.jenkins.plugins.moole.config.MooleProperties;
import jenkins.MasterToSlaveFileCallable;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Archives a Jenkins workspace into a {@code tar.gz} on the build agent,
 * applying exclusion rules to skip noise (build outputs, dependency caches,
 * version control metadata, OS junk).
 *
 * <p>The archive is written to a temp file on the agent and the path is
 * returned. The caller is responsible for opening it for upload and deleting
 * it after.
 *
 * <p>Workspace size is capped at {@link #compressedSizeCapBytes()} bytes
 * (compressed). If exceeded mid-archive, the temp file is deleted and an
 * {@link IOException} is thrown.
 */
public final class WorkspaceArchiver {

    private static final Logger LOG = Logger.getLogger(WorkspaceArchiver.class.getName());

    /** Default cap: 150 MB compressed. Override via {@code moole.maxWorkspaceCompressedBytes}. */
    private static final long DEFAULT_COMPRESSED_CAP_BYTES = 150L * 1024 * 1024;

    /** Directory names skipped wholesale during archival (any depth). */
    private static final Set<String> EXCLUDED_DIRS = Set.of(
            ".git",
            "target", "build", "out", "dist", "bin", "obj",
            "node_modules", "vendor", ".venv", "venv", "__pycache__",
            ".gradle", ".mvn",
            ".idea", ".vscode"
    );

    /** Filename suffixes / exact names to skip. */
    private static final Set<String> EXCLUDED_FILES = Set.of(
            ".DS_Store", "Thumbs.db"
    );

    private static final Set<String> EXCLUDED_SUFFIXES = Set.of(
            ".log", ".tmp"
    );

    private WorkspaceArchiver() {}

    /**
     * Creates the archive on the agent. Returns the agent-side path.
     */
    public static FilePath archive(@NonNull FilePath workspace) throws IOException, InterruptedException {
        long cap = compressedSizeCapBytes();
        String archivePath = workspace.act(new ArchiveCallable(cap));
        return new FilePath(workspace.getChannel(), archivePath);
    }

    public static long compressedSizeCapBytes() {
        return MooleProperties.getInt("maxWorkspaceCompressedBytes",
                (int) Math.min(Integer.MAX_VALUE, DEFAULT_COMPRESSED_CAP_BYTES));
    }

    /**
     * Runs on the agent: walks the workspace, writes a tar.gz, returns the path.
     */
    private static final class ArchiveCallable extends MasterToSlaveFileCallable<String> {

        private static final long serialVersionUID = 1L;
        private final long maxBytes;

        ArchiveCallable(long maxBytes) {
            this.maxBytes = maxBytes;
        }

        @Override
        public String invoke(File workspace, VirtualChannel channel)
                throws IOException, InterruptedException {

            File tempFile = File.createTempFile("moole-scan-", ".tar.gz");
            tempFile.deleteOnExit();

            Path workspacePath = workspace.toPath().toAbsolutePath().normalize();
            int rootLen = workspacePath.toString().length() + 1;

            CountingOutputStream counter;
            try (OutputStream fileOut = Files.newOutputStream(tempFile.toPath());
                 OutputStream buffered = new BufferedOutputStream(fileOut);
                 CountingOutputStream c = new CountingOutputStream(buffered, maxBytes);
                 GzipCompressorOutputStream gz = new GzipCompressorOutputStream(c);
                 TarArchiveOutputStream tar = new TarArchiveOutputStream(gz)) {

                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
                tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);

                walk(workspacePath, workspacePath, rootLen, tar);
                tar.finish();
            } catch (SizeExceededException e) {
                Files.deleteIfExists(tempFile.toPath());
                throw new IOException("Workspace tarball exceeded " + maxBytes
                        + " bytes (compressed). Reduce repo size or raise "
                        + "moole.maxWorkspaceCompressedBytes.", e);
            } catch (IOException | RuntimeException e) {
                Files.deleteIfExists(tempFile.toPath());
                throw e;
            }

            LOG.info("Created Moole workspace archive: " + tempFile.getAbsolutePath()
                    + " (" + tempFile.length() + " bytes compressed)");
            return tempFile.getAbsolutePath();
        }

        private void walk(Path root, Path current, int rootLen,
                          TarArchiveOutputStream tar) throws IOException {
            try (var stream = Files.newDirectoryStream(current)) {
                for (Path entry : stream) {
                    Path fileName = entry.getFileName();
                    if (fileName == null) continue;   // root-like paths — shouldn't happen here
                    String name = fileName.toString();

                    if (Files.isSymbolicLink(entry)) {
                        continue;
                    }
                    if (Files.isDirectory(entry)) {
                        if (EXCLUDED_DIRS.contains(name)) continue;
                        walk(root, entry, rootLen, tar);
                    } else if (Files.isRegularFile(entry)) {
                        if (excludedFile(name)) continue;

                        String relative = entry.toAbsolutePath().normalize()
                                .toString().substring(rootLen)
                                .replace(File.separatorChar, '/');
                        TarArchiveEntry tarEntry = new TarArchiveEntry(entry.toFile(), relative);
                        tar.putArchiveEntry(tarEntry);
                        try (InputStream in = Files.newInputStream(entry)) {
                            in.transferTo(tar);
                        }
                        tar.closeArchiveEntry();
                    }
                }
            }
        }

        private static boolean excludedFile(String name) {
            if (EXCLUDED_FILES.contains(name)) return true;
            for (String suf : EXCLUDED_SUFFIXES) {
                if (name.endsWith(suf)) return true;
            }
            return false;
        }
    }

    /** Output stream that throws when written bytes exceed a limit. */
    private static final class CountingOutputStream extends OutputStream {
        private final OutputStream delegate;
        private final long limit;
        private long written;

        CountingOutputStream(OutputStream delegate, long limit) {
            this.delegate = delegate;
            this.limit = limit;
        }

        @Override public void write(int b) throws IOException {
            check(1);
            delegate.write(b);
            written++;
        }

        @Override public void write(byte[] b, int off, int len) throws IOException {
            check(len);
            delegate.write(b, off, len);
            written += len;
        }

        @Override public void flush() throws IOException { delegate.flush(); }
        @Override public void close() throws IOException { delegate.close(); }

        private void check(int n) throws SizeExceededException {
            if (written + n > limit) {
                throw new SizeExceededException(
                        "Compressed size limit (" + limit + " bytes) exceeded");
            }
        }
    }

    private static final class SizeExceededException extends IOException {
        private static final long serialVersionUID = 1L;
        SizeExceededException(String msg) { super(msg); }
    }
}