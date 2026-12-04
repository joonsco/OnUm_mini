package com.joonsco.onummini;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

final class MusicLibrary {
    record Track(String id, String filename, String title, String artist, String album, String format) {
        boolean matches(String query) {
            String key = query.trim().toLowerCase(Locale.ROOT);
            return (title + " " + artist + " " + album + " " + format).toLowerCase(Locale.ROOT).contains(key);
        }
    }

    private final Context context;
    private final File folder;
    private final File index;
    private final List<Track> tracks = new ArrayList<>();

    MusicLibrary(Context context) throws Exception {
        this.context = context.getApplicationContext();
        folder = new File(context.getFilesDir(), "music");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Cannot open music storage");
        index = new File(folder, "library.json");
        if (!index.exists()) return;
        JSONArray entries = new JSONArray(new String(Files.readAllBytes(index.toPath()), StandardCharsets.UTF_8));
        for (int i = 0; i < entries.length(); i++) {
            JSONObject item = entries.getJSONObject(i);
            Track track = new Track(item.getString("id"), item.getString("filename"),
                    item.getString("title"), item.optString("artist"),
                    item.optString("album"), item.optString("format"));
            if (file(track).isFile()) tracks.add(track);
        }
    }

    synchronized List<Track> snapshot() { return new ArrayList<>(tracks); }

    File file(Track track) { return new File(folder, track.filename()); }

    synchronized void importUri(Uri uri) throws Exception {
        String name = null;
        try (var cursor = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        }
        if (name == null || name.trim().isEmpty()) name = "Audio";
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("File provider did not open " + name);
            importAudio(input, name);
        }
    }

    synchronized void importSample() throws Exception {
        if (tracks.stream().anyMatch(track -> track.id().equals("onum-test-tone"))) return;
        try (InputStream input = context.getResources().openRawResource(R.raw.onum_test_tone)) {
            importAudio(input, "OnUm Test Tone.wav", "onum-test-tone");
        }
    }

    private void importAudio(InputStream input, String name) throws Exception {
        importAudio(input, name, UUID.randomUUID().toString());
    }

    private void importAudio(InputStream input, String name, String id) throws Exception {
        int separator = name.lastIndexOf('.');
        String extension = separator >= 0 ? name.substring(separator + 1) : "";
        String format = extension.matches("[a-zA-Z0-9]{1,8}") ? extension.toUpperCase(Locale.ROOT) : "";
        String filename = id + (format.isEmpty() ? "" : "." + format.toLowerCase(Locale.ROOT));
        File destination = new File(folder, filename);
        try {
            try (OutputStream output = Files.newOutputStream(destination.toPath())) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            Track track;
            MediaMetadataRetriever media = new MediaMetadataRetriever();
            try {
                media.setDataSource(destination.getAbsolutePath());
                if (!"yes".equals(media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))) {
                    throw new IOException(name + " contains no supported audio");
                }
                String fallback = separator > 0 ? name.substring(0, separator) : name;
                track = new Track(id, filename, metadata(media, MediaMetadataRetriever.METADATA_KEY_TITLE, fallback),
                        metadata(media, MediaMetadataRetriever.METADATA_KEY_ARTIST, ""),
                        metadata(media, MediaMetadataRetriever.METADATA_KEY_ALBUM, ""), format);
            } finally {
                media.release();
            }
            List<Track> updated = new ArrayList<>(tracks);
            updated.add(track);
            writeIndex(updated);
            tracks.add(track);
        } catch (Exception failure) {
            Files.deleteIfExists(destination.toPath());
            throw failure;
        }
    }

    private static String metadata(MediaMetadataRetriever media, int key, String fallback) {
        String value = media.extractMetadata(key);
        return value == null || value.trim().isEmpty() ? fallback : value;
    }

    private void writeIndex(List<Track> updated) throws Exception {
        JSONArray entries = new JSONArray();
        for (Track track : updated) {
            entries.put(new JSONObject().put("id", track.id()).put("filename", track.filename())
                    .put("title", track.title()).put("artist", track.artist())
                    .put("album", track.album()).put("format", track.format()));
        }
        File pending = new File(folder, "library.pending");
        Files.write(pending.toPath(), entries.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(pending.toPath(), index.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
