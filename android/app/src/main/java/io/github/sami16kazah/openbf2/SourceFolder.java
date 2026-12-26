package io.github.sami16kazah.openbf2;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * A picked folder whose files are copied or moved into the app. Android gives the app no way to rename a file from
 * the phone's storage into its own folder, so a move is a copy of one file after the other, each original deleted as
 * soon as its copy is complete and on the storage. A large file goes in pieces from its end, each piece cut off the
 * original once it is on the storage, so a move needs free space for one piece only (some files are over 1 GB).
 * Folders and the files the app does not take are left where they are. A move that is stopped goes on when the same
 * folder is chosen again: what is gone from it is in the app.
 */
abstract class SourceFolder {
    static final class Node {
        final String id, name;
        final boolean dir;
        /** In bytes, -1 when the storage does not tell. */
        final long size;

        Node(String id, String name, boolean dir, long size) {
            this.id = id;
            this.name = name;
            this.dir = dir;
            this.size = size;
        }
    }

    interface Count { void add(int bytes) throws IOException; }

    /** An original that is moved from its end. */
    interface Tail extends java.io.Closeable {
        long length() throws IOException;
        void read(long at, byte[] to, int bytes) throws IOException;
        /** Shortens the original to this length. */
        void cut(long length) throws IOException;
    }

    /** The piece a large file is moved in. An original cut short is always a multiple of it, and never empty. */
    static final int PIECE = 32 << 20;
    /** The free space a move needs: a piece, and some for the phone itself. */
    static final long MOVE_SPACE = 150L << 20;

    /** The picked folder's own id and name. */
    abstract Node root();
    abstract List<Node> list(String id) throws IOException;
    abstract InputStream open(Node file) throws IOException;
    abstract Tail tail(Node file) throws IOException;
    /** True when the original is gone. */
    abstract boolean delete(Node file) throws Exception;

    /** Puts a file in place as `out`, whole or not at all; in a move the original goes last. */
    final void take(Node file, File out, boolean move, Count counter) throws IOException {
        File folder = out.getParentFile(), part = new File(out.getPath() + ".part");
        if (folder != null && !folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory())
            throw new IOException("cannot create " + folder);
        File moving = new File(out.getPath() + ".moving");
        if (file.size >= PIECE) {
            if (move) {
                Tail tail = null;
                try {
                    tail = tail(file);
                } catch (Exception e) {
                    // the folder does not allow it: whole, below
                }
                if (tail != null) {
                    moveLarge(file, tail, moving, out, counter);
                    return;
                }
            }
            if (cutShort(file, moving) || finished(file, moving, out))
                throw new IOException("part of " + file.name + " was moved into the app before; choose Move to go on");
        }
        long written = 0;
        boolean whole = false;
        try (InputStream in = open(file); FileOutputStream os = new FileOutputStream(part)) {
            if (in == null) throw new IOException("cannot open " + file.name);
            byte[] buf = new byte[1 << 20];
            for (int n; (n = in.read(buf)) > 0; written += n) {
                os.write(buf, 0, n);
                counter.add(n);
            }
            if (move) os.getFD().sync();                                 // on the storage before the original goes
            whole = file.size < 0 || file.size == written;
        } finally {
            if (!whole) part.delete();
        }
        if (!whole) throw new IOException(file.name + " was read as " + written + " bytes instead of " + file.size);
        out.delete();
        if (!part.renameTo(out)) throw new IOException("cannot write " + out);
        moving.delete();
        if (!move) return;
        if (file.size < 0 || out.length() != file.size)
            throw new IOException("the size of " + file.name + " cannot be checked, so it was not deleted; choose Copy");
        remove(file);
    }

    /** The original was cut by a move that stopped: its end is in `moving`, which has the whole length from the start. */
    private static boolean cutShort(Node file, File moving) {
        return moving.length() > file.size && file.size % PIECE == 0;
    }

    /** All of the original is in `out` already and only its first piece was not deleted yet. */
    private boolean finished(Node file, File moving, File out) throws IOException {
        if (file.size != PIECE || moving.exists() || out.length() <= PIECE) return false;
        byte[] a = new byte[1 << 16], b = new byte[1 << 16];
        try (java.io.DataInputStream x = new java.io.DataInputStream(open(file));
             java.io.DataInputStream y = new java.io.DataInputStream(new java.io.FileInputStream(out))) {
            for (int at = 0; at < PIECE; at += a.length) {
                x.readFully(a);
                y.readFully(b);
                if (!java.util.Arrays.equals(a, b)) return false;
            }
        }
        return true;
    }

    /** Moves a large file piece by piece from its end. At every moment the original and `moving` hold all of it. */
    private void moveLarge(Node file, Tail tail, File moving, File out, Count counter) throws IOException {
        try (Tail from = tail) {
            if (!finished(file, moving, out)) {
                try (java.io.RandomAccessFile to = new java.io.RandomAccessFile(moving, "rw")) {
                    long left = from.length();
                    if (left != file.size) throw new IOException("the size of " + file.name + " changed");
                    if (!cutShort(file, moving)) {
                        to.setLength(0);
                        to.setLength(left);                              // takes no space until it is written
                    }
                    final long whole = to.length();
                    byte[] buf = new byte[1 << 20];
                    while (left > 0) {
                        long start = (left - 1) / PIECE * PIECE;
                        to.seek(start);
                        for (long at = start; at < left; ) {
                            int n = (int) Math.min(buf.length, left - at);
                            from.read(at, buf, n);
                            to.write(buf, 0, n);
                            at += n;
                        }
                        to.getFD().sync();                               // on the storage before the original loses it
                        if (start > 0) from.cut(start);
                        int moved = (int) (left - start);
                        left = start;
                        counter.add(moved);
                    }
                    if (to.length() != whole) throw new IOException("cannot write " + moving);
                }
                out.delete();
                if (!moving.renameTo(out)) throw new IOException("cannot write " + out);
            }
        }
        remove(file);
    }

    private void remove(Node file) throws IOException {
        boolean gone;
        try {
            gone = delete(file);
        } catch (Exception e) {
            gone = false;
        }
        if (!gone) throw new IOException("Android does not let the app delete " + file.name + " from that folder; choose Copy");
    }

    /** A folder the player picked with Android's file picker. */
    static SourceFolder picked(ContentResolver resolver, Uri tree) {
        return new Picked(resolver, tree);
    }

    private static final class Picked extends SourceFolder {
        private final ContentResolver resolver;
        private final Uri tree;

        Picked(ContentResolver resolver, Uri tree) {
            this.resolver = resolver;
            this.tree = tree;
        }

        @Override Node root() {
            String id = DocumentsContract.getTreeDocumentId(tree);
            return new Node(id, id.substring(Math.max(id.lastIndexOf('/'), id.lastIndexOf(':')) + 1), true, -1);
        }

        @Override List<Node> list(String id) throws IOException {
            String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE};
            List<Node> out = new ArrayList<>();
            try (Cursor c = resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)) {
                while (c != null && c.moveToNext())
                    out.add(new Node(c.getString(0), c.getString(1), DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2)),
                            c.isNull(3) ? -1 : c.getLong(3)));
            }
            return out;
        }

        @Override InputStream open(Node file) throws IOException {
            return resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, file.id));
        }

        @Override Tail tail(Node file) throws IOException {
            android.os.ParcelFileDescriptor fd = resolver.openFileDescriptor(
                    DocumentsContract.buildDocumentUriUsingTree(tree, file.id), "rw");
            if (fd == null) throw new IOException("cannot open " + file.name);
            java.nio.channels.FileChannel in = new java.io.FileInputStream(fd.getFileDescriptor()).getChannel();
            java.nio.channels.FileChannel end = new FileOutputStream(fd.getFileDescriptor()).getChannel();
            return new Tail() {
                @Override public long length() throws IOException { return in.size(); }

                @Override public void read(long at, byte[] to, int bytes) throws IOException {
                    java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(to, 0, bytes);
                    while (b.hasRemaining()) {
                        int n = in.read(b, at + b.position());
                        if (n <= 0) throw new IOException(file.name + " ended too early");
                    }
                }

                @Override public void cut(long length) throws IOException {
                    end.truncate(length);
                    if (in.size() != length) throw new IOException("Android does not let the app shorten " + file.name);
                }

                @Override public void close() throws IOException { fd.close(); }
            };
        }

        @Override boolean delete(Node file) throws Exception {
            return DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, file.id));
        }
    }
}
