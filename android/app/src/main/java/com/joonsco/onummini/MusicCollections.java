package com.joonsco.onummini;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

final class MusicCollections {
    record Playlist(String id, String name, List<String> trackIds) {}
    private final SharedPreferences preferences;
    private List<Playlist> playlists = Collections.emptyList();
    private List<String> favorites = Collections.emptyList();
    private boolean readable = true;

    MusicCollections(Context context) {
        preferences = context.getSharedPreferences("music-collections", Context.MODE_PRIVATE);
        try {
            JSONObject stored = new JSONObject(preferences.getString("v1", "{}"));
            List<Playlist> loaded = new ArrayList<>();
            JSONArray lists = stored.optJSONArray("playlists");
            if (lists != null) for (int i = 0; i < lists.length(); i++) {
                JSONObject item = lists.getJSONObject(i);
                loaded.add(new Playlist(item.getString("id"), item.getString("name"), strings(item.getJSONArray("tracks"))));
            }
            playlists = loaded;
            favorites = strings(stored.optJSONArray("favorites"));
        } catch (JSONException error) {
            readable = false;
        }
    }

    List<Playlist> playlists() { return Collections.unmodifiableList(playlists); }
    List<String> favorites() { return Collections.unmodifiableList(favorites); }
    boolean isFavorite(String id) { return favorites.contains(id); }

    boolean toggleFavorite(String id) {
        List<String> updated = new ArrayList<>(favorites);
        if (!updated.remove(id)) updated.add(0, id);
        return save(playlists, updated);
    }

    boolean savePlaylist(Playlist previous, String name, List<String> ids) {
        String title = name.trim();
        if (title.isEmpty()) return false;
        List<Playlist> updated = new ArrayList<>(playlists);
        Playlist replacement = new Playlist(previous == null ? UUID.randomUUID().toString() : previous.id(),
                title, Collections.unmodifiableList(new ArrayList<>(ids)));
        if (previous == null) updated.add(replacement);
        else {
            int index = updated.indexOf(previous);
            if (index < 0) return false;
            updated.set(index, replacement);
        }
        return save(updated, favorites);
    }

    boolean deletePlaylist(String id) {
        List<Playlist> updated = new ArrayList<>(playlists);
        updated.removeIf(item -> item.id().equals(id));
        return save(updated, favorites);
    }

    private static List<String> strings(JSONArray items) throws JSONException {
        List<String> result = new ArrayList<>();
        if (items != null) for (int i = 0; i < items.length(); i++) result.add(items.getString(i));
        return result;
    }

    // 목록과 즐겨찾기를 함께 저장한다. 보관함의 원본 음원은 삭제하지 않는다.
    private boolean save(List<Playlist> updated, List<String> favoriteIds) {
        if (!readable) return false;
        try {
            JSONArray lists = new JSONArray();
            for (Playlist item : updated) {
                lists.put(new JSONObject().put("id", item.id()).put("name", item.name())
                        .put("tracks", new JSONArray(item.trackIds())));
            }
            JSONObject data = new JSONObject().put("playlists", lists).put("favorites", new JSONArray(favoriteIds));
            if (!preferences.edit().putString("v1", data.toString()).commit()) return false;
            playlists = updated;
            favorites = favoriteIds;
            return true;
        } catch (JSONException error) {
            return false;
        }
    }
}
